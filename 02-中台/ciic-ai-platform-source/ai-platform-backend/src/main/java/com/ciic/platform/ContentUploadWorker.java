package com.ciic.platform;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
@Component
@ConditionalOnProperty(name="platform.content-storage.backend",havingValue="aliyun-oss")
public class ContentUploadWorker {
 private final OssCallContentStore store;
 ContentUploadWorker(OssCallContentStore store){this.store=store;}
 @Scheduled(fixedDelayString="${platform.content-storage.upload-interval-ms:1000}")
 public void upload(){store.uploadPending(8);}
}
