package io.github.springstudent.dekstop.server.file.service;

import cn.hutool.core.util.IdUtil;
import com.gysoft.jdbc.bean.Criteria;
import com.gysoft.jdbc.bean.Page;
import com.gysoft.jdbc.bean.SQL;
import com.gysoft.jdbc.bean.Sort;
import io.github.springstudent.dekstop.common.utils.EmptyUtils;
import io.github.springstudent.dekstop.server.file.bean.FileException;
import io.github.springstudent.dekstop.server.file.dao.FileChunkDao;
import io.github.springstudent.dekstop.server.file.dao.FileInfoDao;
import io.github.springstudent.dekstop.server.file.dao.FileUploadProgressDao;
import io.github.springstudent.dekstop.server.file.pojo.FileChunk;
import io.github.springstudent.dekstop.server.file.pojo.FileInfo;
import io.github.springstudent.dekstop.server.file.pojo.FileUploadProgress;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import static com.gysoft.jdbc.bean.FuncBuilder.count;

/**
 * @author ZhouNing
 * @date 2024/12/31 9:18
 **/
@Service
public class FileServiceImpl implements FileService {

    @Resource
    private FileInfoDao fileInfoDao;

    @Resource
    private FileUploadProgressDao fileUploadProgressDao;

    @Resource
    private FileChunkDao fileChunkDao;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String quickUploadFile(String md5, Long fileSize) throws Exception {
        List<FileInfo> fileInfos = fileInfoDao.queryWithCriteria(new Criteria().where(FileInfo::getFileMd5, md5));
        if (EmptyUtils.isNotEmpty(fileInfos)) {
            FileInfo fileInfo = fileInfos.get(0);
            fileInfo.setId(IdUtil.fastSimpleUUID());
            fileInfo.setUploadTime(new Date());
            fileInfoDao.save(fileInfo);
            return fileInfo.getId();
        }
        FileUploadProgress fileUploadProgress = fileUploadProgressDao.queryOne(new Criteria().where(FileUploadProgress::getFileMd5, md5));
        if (fileUploadProgress == null) {
            FileUploadProgress progress = new FileUploadProgress();
            progress.setId(IdUtil.fastSimpleUUID());
            progress.setFileMd5(md5);
            progress.setFileSize(fileSize);
            progress.setFinishSize(0L);
            // 幂等插入:并发 quickUpload 同一 md5 时由 INSERT IGNORE + fileMd5 唯一索引兜底,
            // 返回 0 表示另一请求已创建进度记录,结果同为"需完整上传"
            fileUploadProgressDao.saveIgnore(progress);
        }
        return "-1";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean checkChunk(String md5, Integer chunkNo, Long chunkSize) throws Exception {
        // 锁定进度行,串行化同一 md5 的分片替换与进度扣减,避免并发重复递减
        fileUploadProgressDao.lockProgressByMd5(md5);
        FileChunk fileChunk = fileChunkDao.queryOne(new Criteria().where(FileChunk::getChunkName, md5).and(FileChunk::getChunkNo, chunkNo));
        if (fileChunk != null && fileChunk.getChunkSize() - chunkSize == 0) {
            return true;
        } else if (fileChunk != null) {
            fileChunkDao.deleteWithCriteria(new Criteria().where(FileChunk::getChunkName, md5).and(FileChunk::getChunkNo, chunkNo));
            // 原子递减进度,替代"查出实体→内存加减→整行回写"的读改写(并发下会互相覆盖)
            fileUploadProgressDao.decreaseFinishSize(md5, fileChunk.getChunkSize());
        }
        return false;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String uploadFileChunk(MultipartFile chunk, String md5, Integer chunkNo, String fileName) throws Exception {
        if (chunkNo == null || chunkNo < 1) {
            throw new FileException("分片序号非法");
        }
        if (md5 == null || !md5.matches("^[0-9a-fA-F]{32}$")) {
            throw new FileException("文件md5格式非法");
        }
        // 先锁定进度行,让同一 md5 的分片上传事务串行执行:既保证只有把进度推到 fileSize 的那次
        // 创建 FileInfo(不会并发重复创建),也避免与 checkChunk 的替换/递减交错。
        Long lockedFinishSize = fileUploadProgressDao.lockProgressByMd5(md5);
        if (lockedFinishSize == null) {
            throw new FileException("文件上传进度未初始化");
        }
        FileUploadProgress fileUploadProgress = fileUploadProgressDao.queryOne(new Criteria().where(FileUploadProgress::getFileMd5, md5));
        if (fileUploadProgress == null) {
            throw new FileException("文件上传进度未初始化");
        }
        final long fileSize = fileUploadProgress.getFileSize();
        final long chunkSize = chunk.getSize();
        if (chunkSize < 0 || (fileSize > 0 && chunkSize == 0)) {
            throw new FileException("分片大小非法");
        }
        if (!checkChunk(md5, chunkNo, chunkSize)) {
            FileChunk fileChunk = new FileChunk();
            fileChunk.setChunkNo(chunkNo);
            fileChunk.setChunkName(md5);
            fileChunk.setChunkSize(chunkSize);
            fileChunk.setId(IdUtil.fastSimpleUUID());
            try {
                fileChunkDao.uploadFile(fileChunk, chunk);
            } catch (SQLIntegrityConstraintViolationException e) {
                // 并发上传同一分片:file_chunk 的 UNIQUE(chunkName, chunkNo) 兜底,
                // 该分片已被其他请求接收并记账,视为"已上传",不再重复递改进度
                return "-1";
            }
            // 原子递增进度后重查:并发分片同时递增时,只有把进度精确推到 fileSize 的那次判定为"上传完成"
            fileUploadProgressDao.increaseFinishSize(md5, chunkSize);
            FileUploadProgress progressAfter = fileUploadProgressDao.queryOne(new Criteria().where(FileUploadProgress::getFileMd5, md5));
            if (progressAfter == null) {
                throw new FileException("文件上传进度已被删除");
            }
            long finishSize = progressAfter.getFinishSize();
            if (finishSize == fileSize) {
                //上传完成
                String fileInfoId = IdUtil.fastSimpleUUID();
                FileInfo fileInfo = new FileInfo();
                fileInfo.setId(fileInfoId);
                fileInfo.setFileMd5(md5);
                fileInfo.setFileSize(fileSize);
                if (fileName.indexOf(".") != -1) {
                    fileInfo.setFileName(fileName.substring(0, fileName.lastIndexOf(".")));
                    fileInfo.setSuffix(fileName.substring(fileName.lastIndexOf(".") + 1));
                } else {
                    fileInfo.setFileName(fileName);
                }
                fileInfo.setUploadTime(new Date());
                fileInfoDao.save(fileInfo);
                return fileInfoId;
            } else if (finishSize < fileSize) {
                // 未完成:进度已在 SQL 中原子递增,无需回写
            } else {
                // finishSize > fileSize:拒绝并回滚(方法带事务,分片插入与进度递增一并回滚)
                throw new FileException("分片超出文件大小");
            }
        }
        return "-1";
    }


    @Override
    public void download(String fileInfoId, HttpServletRequest request, HttpServletResponse response) throws Exception {
        FileInfo fileInfo = fileInfoDao.queryOne(fileInfoId);
        if (fileInfo == null) {
            throw new FileException("文件不存在");
        }
        Integer chunkCount = fileChunkDao.queryIntegerWithSql(new SQL().select(count("id")).from(FileChunk.class).where(FileChunk::getChunkName, fileInfo.getFileMd5()));
        if (chunkCount != null && chunkCount > 0) {
            response.setContentLengthLong(fileInfo.getFileSize());
            response.setContentType("application/octet-stream");

            String encodeFileName = null;
            if (EmptyUtils.isNotEmpty(fileInfo.getSuffix())) {
                encodeFileName = URLEncoder.encode(fileInfo.getFileName() + "." + fileInfo.getSuffix(), "UTF-8");
            } else {
                encodeFileName = URLEncoder.encode(fileInfo.getFileName(), "UTF-8");
            }
            response.setHeader("Content-Disposition", "attachment;filename=" + encodeFileName);
            int pageSize = 20;
            int pageNo = 1;
            try (OutputStream out = response.getOutputStream()) {
                while (true) {
                    List<FileChunk> chunkPage = fileChunkDao.pageQueryWithCriteria(new Page(pageNo++, pageSize), new Criteria().where(FileChunk::getChunkName, fileInfo.getFileMd5()).orderBy(new Sort(FileChunk::getChunkNo, "ASC"))).getList();
                    if (EmptyUtils.isEmpty(chunkPage)) {
                        break;
                    }
                    for (FileChunk chunk : chunkPage) {
                        byte[] bytes = chunk.getChunkBlob();
                        if (bytes != null) {
                            out.write(bytes);
                        }
                    }
                    out.flush();
                }
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteFile(List<String> fileInfoIds) throws Exception {
        if (EmptyUtils.isEmpty(fileInfoIds)) {
            return;
        }
        List<FileInfo> fileInfos = fileInfoDao.queryWithCriteria(new Criteria().in(FileInfo::getId, fileInfoIds));
        if (EmptyUtils.isNotEmpty(fileInfos)) {
            List<String> md5s = new ArrayList<>();
            for (FileInfo fileInfo : fileInfos) {
                md5s.add(fileInfo.getFileMd5());
            }
            //查找这些md5对应的所有文件信息
            List<FileInfo> retainFileInfos = fileInfoDao.queryWithCriteria(new Criteria().in(FileInfo::getFileMd5, md5s));
            for (FileInfo fileInfo : retainFileInfos) {
                //如果存在其他文件和待删除文件的md5相同，则不能删除真实文件
                if (!fileInfoIds.contains(fileInfo.getId())) {
                    md5s.removeAll(Arrays.asList(fileInfo.getFileMd5()));
                }
            }
            //删除真实文件
            if (EmptyUtils.isNotEmpty(md5s)) {
                fileChunkDao.deleteWithCriteria(new Criteria().in(FileChunk::getChunkName, md5s));
                fileUploadProgressDao.deleteWithCriteria(new Criteria().in(FileUploadProgress::getFileMd5, md5s));
            }
            //删除文件信息
            fileInfoDao.batchDelete(fileInfoIds);
        }
    }
}
