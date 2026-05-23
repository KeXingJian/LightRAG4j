package com.github.lightrag.service;

import com.github.lightrag.config.AppConfig;
import io.minio.*;
import io.minio.errors.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.InputStream;

@Slf4j
@Service
@RequiredArgsConstructor
public class MinioStorageService {

    private final MinioClient minioClient;
    private final AppConfig.MinioProperties minioProps;

    public void ensureBucket() {
        try {
            String bucket = minioProps.getBucket();
            boolean found = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!found) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("[kxj: MinIO Bucket创建成功 - {}]", bucket);
            }
        } catch (ErrorResponseException e) {
            String code = e.errorResponse().code();
            if ("BucketAlreadyOwnedByYou".equals(code) || "BucketAlreadyExists".equals(code)) {
                log.info("[kxj: MinIO Bucket已存在 - {}]", minioProps.getBucket());
            } else {
                log.error("[kxj: MinIO Bucket初始化失败]", e);
                throw new RuntimeException("MinIO Bucket初始化失败", e);
            }
        } catch (Exception e) {
            log.error("[kxj: MinIO Bucket初始化失败]", e);
            throw new RuntimeException("MinIO Bucket初始化失败", e);
        }
    }

    public void upload(String objectName, InputStream stream, long size, String contentType) {
        try {
            ensureBucket();
            minioClient.putObject(
                    PutObjectArgs.builder()
                            .bucket(minioProps.getBucket())
                            .object(objectName)
                            .stream(stream, size, -1)
                            .contentType(contentType)
                            .build()
            );
            log.info("[kxj: MinIO上传成功 - {} ({} bytes)]", objectName, size);
        } catch (Exception e) {
            log.error("[kxj: MinIO上传失败 - {}]", objectName, e);
            throw new RuntimeException("文件上传失败", e);
        }
    }


    public byte[] download(String objectName) {
        try {
            InputStream stream = minioClient.getObject(
                    GetObjectArgs.builder()
                            .bucket(minioProps.getBucket())
                            .object(objectName)
                            .build()
            );
            byte[] bytes = stream.readAllBytes();
            stream.close();
            log.info("[kxj: MinIO下载成功 - {} ({} bytes)]", objectName, bytes.length);
            return bytes;
        } catch (Exception e) {
            log.error("[kxj: MinIO下载失败 - {}]", objectName, e);
            throw new RuntimeException("文件下载失败", e);
        }
    }

    public void delete(String objectName) {
        try {
            minioClient.removeObject(
                    RemoveObjectArgs.builder()
                            .bucket(minioProps.getBucket())
                            .object(objectName)
                            .build()
            );
            log.info("[kxj: MinIO删除成功 - {}]", objectName);
        } catch (Exception e) {
            log.error("[kxj: MinIO删除失败 - {}]", objectName, e);
        }
    }
}
