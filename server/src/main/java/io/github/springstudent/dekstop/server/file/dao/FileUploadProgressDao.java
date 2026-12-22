package io.github.springstudent.dekstop.server.file.dao;

import com.gysoft.jdbc.dao.EntityDao;
import io.github.springstudent.dekstop.server.file.pojo.FileUploadProgress;

/**
 * @author ZhouNing
 * @date 2024/12/31 9:30
 **/
public interface FileUploadProgressDao extends EntityDao<FileUploadProgress,String> {

    /**
     * 原子递增已完成字节数,替代"查出实体→内存加减→整行回写"的读改写,
     * 并发上传同一文件的多个分片时进度不会互相覆盖。
     */
    void increaseFinishSize(String fileMd5, long delta);

    /**
     * 原子递减已完成字节数(重传前剔除旧分片时使用)。
     */
    void decreaseFinishSize(String fileMd5, long delta);

    /**
     * 幂等插入上传进度:fileMd5 已存在时由 MySQL INSERT IGNORE 静默跳过,
     * 并发 quickUpload 同一 md5 无需依赖捕获异常判断。
     *
     * @return 影响行数,0 表示进度记录已存在
     */
    int saveIgnore(FileUploadProgress progress);

    /**
     * 在当前事务内锁定并读取指定 md5 的进度记录,用于串行化同一文件的分片上传/校验,
     * 避免并发事务同时推进完成进度或重复扣减进度。
     *
     * @return 当前已完成的字节数;记录不存在时返回 null
     */
    Long lockProgressByMd5(String fileMd5);
}
