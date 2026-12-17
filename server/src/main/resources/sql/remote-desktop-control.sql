/*
 Navicat Premium Data Transfer

 Source Server         : localhost
 Source Server Type    : MySQL
 Source Server Version : 50742 (5.7.42)
 Source Host           : localhost:3306
 Source Schema         : remote-desktop-control

 Target Server Type    : MySQL
 Target Server Version : 50742 (5.7.42)
 File Encoding         : 65001

 Date: 02/01/2025 22:56:09
*/

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- ----------------------------
-- Table structure for clipboard
-- ----------------------------
DROP TABLE IF EXISTS `clipboard`;
CREATE TABLE `clipboard`  (
  `id` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `deviceCode` varchar(20) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `fileInfoId` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NULL DEFAULT NULL,
  `fileName` varchar(1000) CHARACTER SET utf8 COLLATE utf8_general_ci NULL DEFAULT NULL,
  `filePid` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NULL DEFAULT NULL,
  `isFile` tinyint(1) NULL DEFAULT NULL COMMENT '0.否，1.是',
  PRIMARY KEY (`id`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8 COLLATE = utf8_general_ci ROW_FORMAT = Dynamic;

-- ----------------------------
-- Table structure for file_chunk
-- ----------------------------
DROP TABLE IF EXISTS `file_chunk`;
CREATE TABLE `file_chunk`  (
  `id` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `chunkNo` int(11) NOT NULL,
  `chunkSize` bigint(20) NOT NULL,
  `chunkName` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `chunkBlob` mediumblob NOT NULL,
  PRIMARY KEY (`id`) USING BTREE,
  -- 并发上传同一 (md5, chunkNo) 时由数据库唯一约束兜底,杜绝重复分片导致拼接文件损坏;
  -- 该联合唯一索引同时覆盖所有按 chunkName 的查询/删除,不再退化为全表扫描。
  UNIQUE KEY `uk_chunkName_chunkNo` (`chunkName`, `chunkNo`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8 COLLATE = utf8_general_ci ROW_FORMAT = Dynamic;

-- ----------------------------
-- Table structure for file_info
-- ----------------------------
DROP TABLE IF EXISTS `file_info`;
CREATE TABLE `file_info`  (
  `id` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `fileName` varchar(1000) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `fileMd5` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `suffix` varchar(50) CHARACTER SET utf8 COLLATE utf8_general_ci NULL DEFAULT NULL,
  `fileSize` bigint(20) NOT NULL,
  `uploadTime` datetime NOT NULL,
  PRIMARY KEY (`id`) USING BTREE,
  -- 秒传(quickUploadFile)与删除去重均按 fileMd5 查询
  KEY `idx_fileMd5` (`fileMd5`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8 COLLATE = utf8_general_ci ROW_FORMAT = Dynamic;

-- ----------------------------
-- Table structure for file_upload_progress
-- ----------------------------
DROP TABLE IF EXISTS `file_upload_progress`;
CREATE TABLE `file_upload_progress`  (
  `id` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `fileMd5` varchar(32) CHARACTER SET utf8 COLLATE utf8_general_ci NOT NULL,
  `fileSize` bigint(20) NOT NULL,
  `finishSize` bigint(20) NOT NULL,
  PRIMARY KEY (`id`) USING BTREE,
  -- 一个 md5 只允许一条进度记录,并发 quickUpload 时由唯一约束兜底
  UNIQUE KEY `uk_fileMd5` (`fileMd5`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8 COLLATE = utf8_general_ci ROW_FORMAT = Dynamic;

-- ----------------------------
-- 已有环境升级(2026-12):对存量库先去重再补索引,重复执行 ALTER 会报 Duplicate key name
-- ----------------------------
-- 1) 清理历史重复分片与重复进度记录(保留每组最早一条):
-- DELETE c1 FROM `file_chunk` c1 JOIN `file_chunk` c2 ON c1.chunkName = c2.chunkName AND c1.chunkNo = c2.chunkNo AND c1.id > c2.id;
-- DELETE p1 FROM `file_upload_progress` p1 JOIN `file_upload_progress` p2 ON p1.fileMd5 = p2.fileMd5 AND p1.id > p2.id;
-- 2) 补索引:
-- ALTER TABLE `file_chunk` ADD UNIQUE KEY `uk_chunkName_chunkNo` (`chunkName`, `chunkNo`);
-- ALTER TABLE `file_upload_progress` ADD UNIQUE KEY `uk_fileMd5` (`fileMd5`);
-- ALTER TABLE `file_info` ADD KEY `idx_fileMd5` (`fileMd5`);

SET FOREIGN_KEY_CHECKS = 1;
