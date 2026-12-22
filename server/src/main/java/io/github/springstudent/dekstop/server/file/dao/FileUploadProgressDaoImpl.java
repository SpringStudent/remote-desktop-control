package io.github.springstudent.dekstop.server.file.dao;

import com.gysoft.jdbc.dao.EntityDaoImpl;
import io.github.springstudent.dekstop.server.file.pojo.FileUploadProgress;
import org.springframework.stereotype.Repository;

/**
 * @author ZhouNing
 * @date 2024/12/31 9:31
 **/
@Repository
public class FileUploadProgressDaoImpl extends EntityDaoImpl<FileUploadProgress,String> implements FileUploadProgressDao {

    private static final String INCREASE_SQL = "UPDATE file_upload_progress SET finishSize = finishSize + ? WHERE fileMd5 = ?";

    private static final String DECREASE_SQL = "UPDATE file_upload_progress SET finishSize = finishSize - ? WHERE fileMd5 = ?";

    private static final String INSERT_IGNORE_SQL = "INSERT IGNORE INTO file_upload_progress (id, fileMd5, fileSize, finishSize) VALUES (?,?,?,?)";

    private static final String LOCK_PROGRESS_SQL = "SELECT finishSize FROM file_upload_progress WHERE fileMd5 = ? FOR UPDATE";

    @Override
    public void increaseFinishSize(String fileMd5, long delta) {
        jdbcTemplate.update(INCREASE_SQL, delta, fileMd5);
    }

    @Override
    public void decreaseFinishSize(String fileMd5, long delta) {
        jdbcTemplate.update(DECREASE_SQL, delta, fileMd5);
    }

    @Override
    public int saveIgnore(FileUploadProgress progress) {
        return jdbcTemplate.update(INSERT_IGNORE_SQL, progress.getId(), progress.getFileMd5(), progress.getFileSize(), progress.getFinishSize());
    }

    @Override
    public Long lockProgressByMd5(String fileMd5) {
        return jdbcTemplate.query(LOCK_PROGRESS_SQL, rs -> {
            if (rs.next()) {
                return rs.getLong(1);
            }
            return null;
        }, fileMd5);
    }
}
