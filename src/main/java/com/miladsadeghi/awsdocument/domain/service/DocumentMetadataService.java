package com.miladsadeghi.awsdocument.domain.service;

import com.miladsadeghi.awsdocument.domain.exception.DocumentNotFoundException;
import com.miladsadeghi.awsdocument.domain.model.DocumentMetadata;
import com.miladsadeghi.awsdocument.infrastracture.cache.MetadataCache;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

@Service
@Slf4j
public class DocumentMetadataService {

  private final S3Client s3Client;
  private final String bucket;
  private final MetadataCache metadataCache;

  public DocumentMetadataService(S3Client s3Client, @Value("${aws.s3.bucket}") String bucket,
      MetadataCache metadataCache) {
    this.s3Client = s3Client;
    this.bucket = bucket;
    this.metadataCache = metadataCache;
  }

  public DocumentMetadata getMetadata(String documentKey) {
    String cacheKey = "doc-metadata:" + documentKey;
    Optional<DocumentMetadata> cached = metadataCache.read(cacheKey);
    if (cached.isPresent()) {
      log.info("Cache HIT — {}", cacheKey);
      return cached.get();
    }

    log.info("Cache MISS — {}", cacheKey);
    DocumentMetadata metadata = fetchFromS3(documentKey);   // S3 errors SHOULD propagate
    metadataCache.write(cacheKey, metadata);
    return metadata;
  }

  private DocumentMetadata fetchFromS3(String documentKey) {
    try {
      HeadObjectResponse head = s3Client.headObject(
          HeadObjectRequest.builder().bucket(bucket).key(documentKey).build());
      return new DocumentMetadata(documentKey, head.contentLength(),
          head.contentType());

    } catch (NoSuchKeyException e) {
      log.warn("Object not found in S3 — bucket: {}, key: {}", bucket, documentKey);
      throw new DocumentNotFoundException("Document not found: " + documentKey);
    }

  }
}
