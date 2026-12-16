/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.s3;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.TenantPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.DirectoryUpload;
import software.amazon.awssdk.transfer.s3.model.UploadDirectoryRequest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The Class S3Facade.
 */
@Component
public class S3Facade {
    /**
     * The Constant logger.
     */
    private static final Logger logger = LoggerFactory.getLogger(S3Facade.class);
    /** The Constant AWS_ACCESS_KEY_ID. */
    private static final String AWS_ACCESS_KEY_ID = Configuration.get("AWS_ACCESS_KEY_ID");
    /** The Constant AWS_SECRET_ACCESS_KEY. */
    private static final String AWS_SECRET_ACCESS_KEY = Configuration.get("AWS_SECRET_ACCESS_KEY");
    /** The Constant DIRIGIBLE_S3_PROVIDER. */
    private static final String DIRIGIBLE_S3_PROVIDER = Configuration.get("DIRIGIBLE_S3_PROVIDER", "aws");
    /** The Constant LOCALSTACK_URI. */
    private static final String DEFAULT_LOCALSTACK_URI = "https://s3.localhost.localstack.cloud:4566";

    /** The most keys one DeleteObjects request accepts. */
    static final int DELETE_BATCH_SIZE = 1000;

    /** The Constant FOLDER_SUFFIX. */
    private static final String FOLDER_SUFFIX = "/";
    /** The instance. */
    private static S3Facade INSTANCE;

    /** The tenant path resolved. */
    private final TenantPathResolver tenantPathResolver;
    /** The s 3. */
    private S3Client s3;

    /**
     * Instantiates a new s 3 facade.
     *
     * @param tenantPathResolver the tenant path resolved
     */
    S3Facade(TenantPathResolver tenantPathResolver) {
        this.tenantPathResolver = tenantPathResolver;
        INSTANCE = this;
    }

    /**
     * Upload directory.
     *
     * @param sourceDirectory the source directory
     */
    public static void uploadDirectory(String sourceDirectory) {
        String bucket = getBucketName();
        S3TransferManager transferManager = S3TransferManager.create();

        DirectoryUpload directoryUpload = transferManager.uploadDirectory(UploadDirectoryRequest.builder()
                                                                                                .source(Paths.get(sourceDirectory))
                                                                                                .bucket(bucket)
                                                                                                .build());

        directoryUpload.completionFuture()
                       .join();
    }

    /**
     * Gets the bucket name.
     *
     * @return the bucket name
     */
    private static String getBucketName() {
        return Configuration.get("DIRIGIBLE_S3_BUCKET", "cmis-bucket");
    }

    /**
     * Delete.
     *
     * @param name the name
     */
    public static void delete(String name) {
        String tenantName = INSTANCE.tenantPathResolver.resolve(name);
        String bucket = getBucketName();
        if (isFolderPath(tenantName)) {
            deleteFolder(tenantName);
        } else {
            DeleteObjectRequest objectRequest = DeleteObjectRequest.builder()
                                                                   .bucket(bucket)
                                                                   .key(tenantName)
                                                                   .build();

            S3Facade.get()
                    .getS3Client()
                    .deleteObject(objectRequest);
        }
    }

    /**
     * Checks if is folder path.
     *
     * @param path the path
     * @return true, if is folder path
     */
    private static boolean isFolderPath(String path) {
        return path.endsWith(FOLDER_SUFFIX);
    }

    /**
     * Deletes every object under the prefix, in batches of at most {@value #DELETE_BATCH_SIZE} keys -
     * the most one DeleteObjects request accepts. Uses the configured client, the one {@link #put} and
     * {@link #get} use.
     *
     * @param prefix the prefix
     * @throws IllegalStateException if S3 reports a key it could not delete - the batches sent before
     *         stay deleted, so a repeated call deletes the rest
     */
    public static void deleteFolder(String prefix) {
        String tenantPrefix = INSTANCE.tenantPathResolver.resolve(prefix);
        String bucket = getBucketName();
        S3Client s3Client = S3Facade.get()
                                    .getS3Client();
        ListObjectsV2Request request = ListObjectsV2Request.builder()
                                                           .bucket(bucket)
                                                           .prefix(tenantPrefix)
                                                           .build();
        List<ObjectIdentifier> objectIdentifiers = s3Client.listObjectsV2Paginator(request)
                                                           .contents()
                                                           .stream()
                                                           .map(o -> ObjectIdentifier.builder()
                                                                                     .key(o.key())
                                                                                     .build())
                                                           .collect(Collectors.toList());
        deleteObjects(s3Client, bucket, objectIdentifiers, tenantPrefix);
    }

    /**
     * Deletes the keys in batches of at most {@value #DELETE_BATCH_SIZE}.
     *
     * @param s3Client the client
     * @param bucket the bucket
     * @param objectIdentifiers the keys
     * @param scope the prefix or key the delete is about, named in the error
     * @throws IllegalStateException if S3 reports a key it could not delete
     */
    private static void deleteObjects(S3Client s3Client, String bucket, List<ObjectIdentifier> objectIdentifiers, String scope) {
        for (int from = 0; from < objectIdentifiers.size(); from += DELETE_BATCH_SIZE) {
            List<ObjectIdentifier> batch = objectIdentifiers.subList(from, Math.min(from + DELETE_BATCH_SIZE, objectIdentifiers.size()));
            DeleteObjectsRequest deleteObjectsRequest = DeleteObjectsRequest.builder()
                                                                            .bucket(bucket)
                                                                            .delete(Delete.builder()
                                                                                          .objects(batch)
                                                                                          .quiet(true)
                                                                                          .build())
                                                                            .build();
            List<S3Error> errors = s3Client.deleteObjects(deleteObjectsRequest)
                                           .errors();
            if (!errors.isEmpty()) {
                S3Error first = errors.get(0);
                throw new IllegalStateException("Could not delete [" + errors.size() + "] object(s) under [" + scope + "] in bucket ["
                        + bucket + "], the first one [" + first.key() + "]: " + first.code() + " " + first.message());
            }
        }
    }


    /**
     * Gets the s3 client.
     *
     * @return the s3 client
     */
    private S3Client getS3Client() {
        return INSTANCE.s3;
    }

    /**
     * Gets the S3Facade.
     *
     * @return the s3 facade
     */
    public static S3Facade get() {
        if (INSTANCE.s3 == null) {
            INSTANCE.initClient();
        }
        return INSTANCE;
    }

    /**
     * Initializes the client.
     */
    private void initClient() {
        String bucket = getBucketName();

        if (DIRIGIBLE_S3_PROVIDER.equals("aws")) {
            if (AWS_ACCESS_KEY_ID == null || AWS_SECRET_ACCESS_KEY == null) {
                logger.warn("AWS_ACCESS_KEY_ID or AWS_SECRET_ACCESS_KEY not set, so assuming runing on AWS");
                s3 = S3Client.builder()
                             .build();
            } else {
                AwsBasicCredentials credentials = AwsBasicCredentials.create(AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY);
                s3 = S3Client.builder()
                             .credentialsProvider(StaticCredentialsProvider.create(credentials))
                             .build();
            }
        } else if (DIRIGIBLE_S3_PROVIDER.equals("localstack")) {
            s3 = S3Client.builder()
                         .endpointOverride(URI.create(DEFAULT_LOCALSTACK_URI))
                         .build();
            createBucket(bucket);
        } else {
            logger.warn("Unknown S3 provider via DIRIGIBLE_S3_PROVIDER: " + DIRIGIBLE_S3_PROVIDER);
        }
    }

    /**
     * Creates the bucket.
     *
     * @param bucket the bucket
     */
    private void createBucket(String bucket) {
        CreateBucketRequest createBucketRequest = CreateBucketRequest.builder()
                                                                     .bucket(bucket)
                                                                     .build();

        try {
            s3.createBucket(createBucketRequest);
        } catch (BucketAlreadyOwnedByYouException ex) {
            logger.debug("Bucket: [" + bucket + "] already created", ex);
        }
    }

    /**
     * Gets the.
     *
     * @param name the name
     * @return the byte[]
     * @throws IOException Signals that an I/O exception has occurred.
     */
    public static byte[] get(String name) throws IOException {
        ResponseInputStream<GetObjectResponse> response = getResponseInputStream(name);
        return response.readAllBytes();
    }

    public static ResponseInputStream<GetObjectResponse> getResponseInputStream(String name) {
        String bucket = getBucketName();

        String tenantName = INSTANCE.tenantPathResolver.resolve(name);
        return S3Facade.get()
                       .getS3Client()
                       .getObject(GetObjectRequest.builder()
                                                  .bucket(bucket)
                                                  .key(tenantName)
                                                  .build());
    }

    /**
     * Update.
     *
     * @param name the name
     * @param inputStream the input stream
     */
    public static void update(String name, byte[] inputStream) {
        // will upload the updated object to S3, overwriting the existing object
        // TODO fix update
        put(name, inputStream, "");
    }

    /**
     * Put.
     *
     * @param name the name
     * @param input the input
     * @param contentType the content type
     */
    public static void put(String name, byte[] input, String contentType) {
        RequestBody requestBody = RequestBody.fromBytes(input);
        put(name, contentType, requestBody);
    }

    private static void put(String name, String contentType, RequestBody requestBody) {
        String tenantName = INSTANCE.tenantPathResolver.resolve(name);
        String bucket = getBucketName();
        PutObjectRequest objectRequest;
        if (isFolderPath(tenantName)) {
            objectRequest = PutObjectRequest.builder()
                                            .bucket(bucket)
                                            .key(tenantName)
                                            .build();
        } else {
            objectRequest = PutObjectRequest.builder()
                                            .bucket(bucket)
                                            .key(tenantName)
                                            .contentType(contentType)
                                            .build();
        }
        S3Facade.get()
                .getS3Client()
                .putObject(objectRequest, requestBody);
    }

    public static void put(String name, InputStream inputStream, long contentLength, String contentType) {
        RequestBody requestBody = RequestBody.fromInputStream(inputStream, contentLength);
        put(name, contentType, requestBody);
    }

    /**
     * List objects.
     *
     * @param path the path
     * @return the list
     */
    public static List<S3Object> listObjects(String path) {
        String tenantPath = INSTANCE.tenantPathResolver.resolve(path);

        String bucket = getBucketName();
        ListObjectsV2Request listObjectsV2Request = ListObjectsV2Request.builder()
                                                                        .bucket(bucket)
                                                                        .prefix(tenantPath)
                                                                        .build();

        ListObjectsV2Response listObjectsV2Response = S3Facade.get()
                                                              .getS3Client()
                                                              .listObjectsV2(listObjectsV2Request);

        List<S3Object> contents = listObjectsV2Response.contents();

        logger.debug("Number of objects in the bucket: [{}]", contents.size());
        return contents;
    }

    /**
     * Renames a file or a folder. S3 has no rename, so every key is copied to its new key and the old
     * keys are deleted only after all the copies succeeded: a failure part-way leaves the source
     * untouched (the copies made so far, and only those, are removed again), never half-renamed. A
     * folder is every key under its prefix, the zero-byte folder marker included. Both paths go through
     * the tenant prefix like every other operation of this class.
     * <p>
     * Once every copy exists the rename has happened and the new location is the truth: should deleting
     * the old keys then fail (it is tried twice), that is logged with the leftover keys and the call
     * returns normally, so whoever carried access rules to the new location keeps them there.
     * <p>
     * S3's CopyObject has no "only if absent" condition, so a name taken between the checks and the
     * copy of that key cannot be excluded entirely; each key is checked again right before it is
     * copied, and a rollback removes only keys this call created, never a key that was there before it
     * copied.
     *
     * @param path the file ({@code a/b.txt}) or folder ({@code a/b/}) to rename
     * @param newPath the new path, of the same kind
     * @throws Refusal (409) if the target name is taken: a file or folder (or, for a file, a folder of
     *         that name) already exists there
     * @throws IllegalArgumentException if the paths are of different kinds, or a folder would move into
     *         itself, or the folder does not exist
     * @throws IllegalStateException if a copy failed (nothing was renamed then)
     */
    public static void rename(String path, String newPath) {
        String source = INSTANCE.tenantPathResolver.resolve(path);
        String target = INSTANCE.tenantPathResolver.resolve(newPath);
        boolean folder = isFolderPath(source);
        if (folder != isFolderPath(target)) {
            throw new IllegalArgumentException("Cannot rename [" + source + "] to [" + target + "]: a file cannot become a folder");
        }
        if (source.equals(target)) {
            return;
        }
        if (folder && target.startsWith(source)) {
            throw new IllegalArgumentException("Cannot rename folder [" + source + "] into itself [" + target + "]");
        }
        String bucket = getBucketName();
        S3Client s3Client = S3Facade.get()
                                    .getS3Client();
        List<String> sourceKeys = folder ? keysUnder(s3Client, bucket, source) : List.of(source);
        if (folder && sourceKeys.isEmpty()) {
            throw new IllegalArgumentException("Cannot rename [" + source + "]: no such folder");
        }
        if (nameTaken(s3Client, bucket, target, folder)) {
            throw targetTaken(source, target);
        }

        List<String> copied = new ArrayList<>();
        try {
            for (String key : sourceKeys) {
                String newKey = target + key.substring(source.length());
                if (objectExists(s3Client, bucket, newKey)) {
                    throw targetTaken(source, newKey);
                }
                s3Client.copyObject(CopyObjectRequest.builder()
                                                     .sourceBucket(bucket)
                                                     .sourceKey(key)
                                                     .destinationBucket(bucket)
                                                     .destinationKey(newKey)
                                                     .build());
                copied.add(newKey);
            }
        } catch (Refusal ex) {
            removeQuietly(s3Client, bucket, copied, target);
            throw ex;
        } catch (RuntimeException ex) {
            removeQuietly(s3Client, bucket, copied, target);
            throw new IllegalStateException("Could not rename [" + source + "] to [" + target + "] in bucket [" + bucket
                    + "], nothing was renamed: " + ex.getMessage(), ex);
        }

        deleteOldKeys(s3Client, bucket, sourceKeys, source, target);
    }

    private static Refusal targetTaken(String source, String target) {
        logger.warn("Cannot rename [{}]: [{}] already exists", LogSanitizer.sanitize(source), LogSanitizer.sanitize(target));
        String trimmed = target.endsWith(FOLDER_SUFFIX) ? target.substring(0, target.length() - 1) : target;
        return Refusal.conflict("application-core:refusals.cms.nameTaken", "An item named {name} already exists in this folder.", "name",
                trimmed.substring(trimmed.lastIndexOf('/') + 1));
    }

    /**
     * Whether the target name is taken: its key, a folder of that name for a file, a file of that name
     * for a folder.
     */
    private static boolean nameTaken(S3Client s3Client, String bucket, String target, boolean folder) {
        if (folder) {
            return !keysUnder(s3Client, bucket, target, 1).isEmpty()
                    || objectExists(s3Client, bucket, target.substring(0, target.length() - 1));
        }
        return objectExists(s3Client, bucket, target) || !keysUnder(s3Client, bucket, target + FOLDER_SUFFIX, 1).isEmpty();
    }

    /**
     * Deletes the old keys once the copies exist; a failure (after one retry) is logged, never thrown.
     */
    private static void deleteOldKeys(S3Client s3Client, String bucket, List<String> sourceKeys, String source, String target) {
        try {
            deleteObjects(s3Client, bucket, toIdentifiers(sourceKeys), source);
            return;
        } catch (RuntimeException first) {
            logger.warn("Deleting the old keys of [{}] failed, trying once more", LogSanitizer.sanitize(source), first);
        }
        try {
            deleteObjects(s3Client, bucket, toIdentifiers(sourceKeys), source);
        } catch (RuntimeException ex) {
            logger.error(
                    "Renamed [{}] to [{}] in bucket [{}], but the old keys could not all be deleted and are left behind ([{}] key(s), the first [{}])",
                    LogSanitizer.sanitize(source), LogSanitizer.sanitize(target), LogSanitizer.sanitize(bucket), sourceKeys.size(),
                    LogSanitizer.sanitize(sourceKeys.get(0)), ex);
        }
    }

    private static boolean objectExists(S3Client s3Client, String bucket, String key) {
        try {
            s3Client.headObject(HeadObjectRequest.builder()
                                                 .bucket(bucket)
                                                 .key(key)
                                                 .build());
            return true;
        } catch (NoSuchKeyException ex) {
            logger.debug("[{}] is missing", LogSanitizer.sanitize(key), ex);
            return false;
        }
    }

    private static List<String> keysUnder(S3Client s3Client, String bucket, String prefix) {
        return keysUnder(s3Client, bucket, prefix, Integer.MAX_VALUE);
    }

    /** Lists the keys under the prefix, page by page, up to {@code limit} of them. */
    private static List<String> keysUnder(S3Client s3Client, String bucket, String prefix, int limit) {
        List<String> keys = new ArrayList<>();
        String continuationToken = null;
        do {
            ListObjectsV2Response page = s3Client.listObjectsV2(ListObjectsV2Request.builder()
                                                                                    .bucket(bucket)
                                                                                    .prefix(prefix)
                                                                                    .continuationToken(continuationToken)
                                                                                    .build());
            for (S3Object object : page.contents()) {
                keys.add(object.key());
                if (keys.size() >= limit) {
                    return keys;
                }
            }
            continuationToken = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
        } while (continuationToken != null);
        return keys;
    }

    private static List<ObjectIdentifier> toIdentifiers(List<String> keys) {
        return keys.stream()
                   .map(key -> ObjectIdentifier.builder()
                                               .key(key)
                                               .build())
                   .collect(Collectors.toList());
    }

    /**
     * Takes back the copies of a rename that failed; a failure here is logged, the source is intact.
     */
    private static void removeQuietly(S3Client s3Client, String bucket, List<String> copiedKeys, String target) {
        if (copiedKeys.isEmpty()) {
            return;
        }
        try {
            deleteObjects(s3Client, bucket, toIdentifiers(copiedKeys), target);
        } catch (RuntimeException ex) {
            logger.warn("Could not remove the [{}] partial copy(ies) under [{}] after a failed rename", copiedKeys.size(),
                    LogSanitizer.sanitize(target), ex);
        }
    }

    /**
     * Exists.
     *
     * @param keyName the key name
     * @return true, if successful
     */
    public static boolean exists(String keyName) {
        String tenantKeyName = INSTANCE.tenantPathResolver.resolve(keyName);
        String bucket = getBucketName();
        try {
            HeadObjectRequest objectRequest = HeadObjectRequest.builder()
                                                               .key(tenantKeyName)
                                                               .bucket(bucket)
                                                               .build();

            HeadObjectResponse objectHead = S3Facade.get()
                                                    .getS3Client()
                                                    .headObject(objectRequest);
            objectHead.contentType();
            return true;
        } catch (BucketAlreadyExistsException | BucketAlreadyOwnedByYouException ex) {
            logger.debug("[{}] already exists", tenantKeyName, ex);
            return true;
        } catch (NoSuchKeyException ex) {
            logger.debug("[{}] is missing", tenantKeyName, ex);
            return false;
        } catch (S3Exception ex) {
            logger.warn("Returning false for [{}]", tenantKeyName, ex);
            return false;
        }
    }

    /**
     * Gets the object content type.
     *
     * @param keyName the key name
     * @return the object content type
     */
    public static String getObjectContentType(String keyName) {
        String bucket = getBucketName();
        String tenantKeyName = INSTANCE.tenantPathResolver.resolve(keyName);
        try {
            HeadObjectRequest objectRequest = HeadObjectRequest.builder()
                                                               .key(tenantKeyName)
                                                               .bucket(bucket)
                                                               .build();

            HeadObjectResponse objectHead = S3Facade.get()
                                                    .getS3Client()
                                                    .headObject(objectRequest);
            return objectHead.contentType();
        } catch (S3Exception e) {
            logger.error(e.awsErrorDetails()
                          .errorMessage());
            return "";
        }
    }

    /**
     * Sets the client for test container.
     *
     * @param localstackUri the new client for test container
     * @param bucket the bucket
     */
    public static void setClientForTestContainer(URI localstackUri, String bucket) {
        S3Facade.get()
                .setS3Client(S3Client.builder()
                                     .endpointOverride(localstackUri)
                                     .build());
        S3Facade.get()
                .createBucket(bucket);
    }

    /**
     * Sets the s3 client.
     *
     * @param s3 the new s3 client
     */
    public void setS3Client(S3Client s3) {
        INSTANCE.s3 = s3;
    }
}
