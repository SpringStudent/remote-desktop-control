package io.github.springstudent.dekstop.server.file.dao;

import com.gysoft.jdbc.dao.EntityDaoImpl;
import io.github.springstudent.dekstop.server.file.pojo.FileChunk;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Repository;
import org.springframework.web.multipart.MultipartFile;

import javax.sql.DataSource;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;

/**
 * @author ZhouNing
 * @date 2024/12/31 9:30
 **/
@Repository
public class FileChunkDaoImpl extends EntityDaoImpl<FileChunk, String> implements FileChunkDao {

    @Override
    public void uploadFile(FileChunk fileChunk, MultipartFile chunk) throws Exception {
        final DataSource dataSource = jdbcTemplate.getDataSource();
        final Connection conn = DataSourceUtils.getConnection(dataSource);
        try {
            final String sql = "INSERT INTO file_chunk (id,chunkNo,chunkSize,chunkName,chunkBlob)VALUES(?,?,?,?,?)";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, fileChunk.getId());
                ps.setInt(2, fileChunk.getChunkNo());
                ps.setLong(3, fileChunk.getChunkSize());
                ps.setString(4, fileChunk.getChunkName());
                try (InputStream in = chunk.getInputStream()) {
                    ps.setBinaryStream(5, in);
                    ps.executeUpdate();
                }
            }
        } finally {
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
    }
}
