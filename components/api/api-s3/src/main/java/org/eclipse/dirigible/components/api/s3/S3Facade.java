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
import org.eclipse.dirigible.components.engine.cms.TenantPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3BaseClientBuilder;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.CompletedDirectoryUpload;
import software.amazon.awssdk.transfer.s3.model.DirectoryUpload;
import software.amazon.awssdk.transfer.s3.model.FailedFileUpload;
import software.amazon.awssdk.transfer.s3.model.UploadDirectoryRequest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Paths;
import java.util.List;
import java.util.Objects;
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
    private volatile S3Client s3;
    /**
     * The message of the last failed initialisation, so a failure retried on every call is logged in
     * full once.
     */
    private String lastInitFailure;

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
        // creates the bucket of a configured store the first time, as every other operation does
        S3Facade.get();
        try (S3AsyncClient asyncClient = ClientSettings.fromConfiguration()
                                                       .asyncClient();
                S3TransferManager transferManager = S3TransferManager.builder()
                                                                     .s3Client(asyncClient)
                                                                     .build()) {
            DirectoryUpload directoryUpload = transferManager.uploadDirectory(UploadDirectoryRequest.builder()
                                                                                                    .source(Paths.get(sourceDirectory))
                                                                                                    .s3Prefix(
                                                                                                            INSTANCE.tenantPathResolver.resolve(
                                                                                                                    FOLDER_SUFFIX))
                                                                                                    .bucket(bucket)
                                                                                                    .build());

            CompletedDirectoryUpload completed = directoryUpload.completionFuture()
                                                                .join();
            if (!completed.failedTransfers()
                          .isEmpty()) {
                FailedFileUpload first = completed.failedTransfers()
                                                  .get(0);
                throw new IllegalStateException("Uploading [" + sourceDirectory + "] failed for " + completed.failedTransfers()
                                                                                                             .size()
                        + " file(s), the first: " + first.exception()
                                                         .getMessage(),
                        first.exception());
            }
        }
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
                throw new IllegalStateException("Could not delete [" + errors.size() + "] object(s) under [" + tenantPrefix
                        + "] in bucket [" + bucket + "], the first one [" + first.key() + "]: " + first.code() + " " + first.message());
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
            try {
                INSTANCE.initClient();
            } catch (RuntimeException ex) {
                INSTANCE.logInitFailure(ex);
                throw ex;
            }
        }
        return INSTANCE;
    }

    /**
     * Initializes the client once, for concurrent first callers alike. The client is published only
     * after the bucket of a configured store is known to exist, so a failed initialization leaves no
     * half-initialized client for later calls to use silently - the next call tries again.
     */
    private synchronized void initClient() {
        if (s3 != null) {
            return;
        }
        String provider = Configuration.get("DIRIGIBLE_S3_PROVIDER", "aws");
        ClientSettings settings = ClientSettings.fromConfiguration();

        boolean ensureBucket;
        if (provider.equals("aws")) {
            if (settings.accessKeyId() == null || settings.secretAccessKey() == null) {
                logger.warn("AWS_ACCESS_KEY_ID or AWS_SECRET_ACCESS_KEY not set, so assuming runing on AWS");
            }
            ensureBucket = settings.endpoint() != null;
        } else if (provider.equals("localstack")) {
            ensureBucket = true;
        } else {
            logger.warn("Unknown S3 provider via DIRIGIBLE_S3_PROVIDER: {}", LogSanitizer.sanitize(provider));
            return;
        }

        S3Client client = settings.client();
        try {
            if (ensureBucket) {
                ensureBucket(client, getBucketName(), settings.location());
            }
        } catch (RuntimeException ex) {
            client.close();
            throw ex;
        }
        s3 = client;
        lastInitFailure = null;
    }

    /**
     * Initialisation is retried on every call while it fails, so the full ERROR is logged the first
     * time a failure message occurs and a repeat of the same one at DEBUG.
     */
    private void logInitFailure(RuntimeException ex) {
        if (Objects.equals(lastInitFailure, ex.getMessage())) {
            logger.debug("S3 initialisation failed again: {}", LogSanitizer.sanitize(ex.getMessage()), ex);
        } else {
            lastInitFailure = ex.getMessage();
            logger.error("S3 initialisation failed: {}", LogSanitizer.sanitize(ex.getMessage()), ex);
        }
    }

    /**
     * Builds an S3 client. A blank endpoint, region or credential pair leaves that part to the SDK's
     * default chain.
     *
     * @param endpoint the endpoint override of an S3-compatible store, or null
     * @param region the region, or null
     * @param pathStyleAccess whether buckets are addressed in the request path
     * @param accessKeyId the access key id, or null
     * @param secretAccessKey the secret access key, or null
     * @return the client
     */
    static S3Client buildClient(String endpoint, String region, boolean pathStyleAccess, String accessKeyId, String secretAccessKey) {
        return new ClientSettings(endpoint, region, pathStyleAccess, accessKeyId, secretAccessKey).client();
    }

    /**
     * The settings every S3 client of the facade - the synchronous one and the asynchronous one the
     * transfer manager needs - is built from, so they cannot drift.
     *
     * @param endpoint the endpoint override of an S3-compatible store, or null
     * @param region the region, or null
     * @param pathStyleAccess whether buckets are addressed in the request path
     * @param accessKeyId the access key id, or null
     * @param secretAccessKey the secret access key, or null
     */
    record ClientSettings(String endpoint, String region, boolean pathStyleAccess, String accessKeyId, String secretAccessKey) {

        /**
         * Reads the settings. {@code AWS_REGION} wins over {@code AWS_DEFAULT_REGION}, which is used only
         * when it is unset.
         *
         * @return the settings
         */
        static ClientSettings fromConfiguration() {
            String endpoint = Configuration.get("DIRIGIBLE_S3_ENDPOINT");
            if (endpoint == null && "localstack".equals(Configuration.get("DIRIGIBLE_S3_PROVIDER", "aws"))) {
                endpoint = DEFAULT_LOCALSTACK_URI;
            }
            String region = Configuration.get("AWS_REGION");
            if (region == null || region.isBlank()) {
                region = Configuration.get("AWS_DEFAULT_REGION");
            }
            return new ClientSettings(endpoint, region, Boolean.parseBoolean(Configuration.get("DIRIGIBLE_S3_PATH_STYLE_ACCESS", "false")),
                    Configuration.get("AWS_ACCESS_KEY_ID"), Configuration.get("AWS_SECRET_ACCESS_KEY"));
        }

        /** Where the store is, for a message an operator reads: the endpoint, else the AWS region. */
        String location() {
            if (endpoint != null && !endpoint.isBlank()) {
                return endpoint.trim();
            }
            return "AWS, region " + (region == null || region.isBlank() ? "from the SDK default chain" : region.trim());
        }

        S3Client client() {
            return configure(S3Client.builder()).build();
        }

        S3AsyncClient asyncClient() {
            return configure(S3AsyncClient.builder()).build();
        }

        private <B extends S3BaseClientBuilder<B, C>, C> B configure(B builder) {
            builder.forcePathStyle(pathStyleAccess);
            if (endpoint != null && !endpoint.isBlank()) {
                builder.endpointOverride(URI.create(endpoint.trim()));
            }
            if (region != null && !region.isBlank()) {
                builder.region(Region.of(region.trim()));
            }
            if (accessKeyId != null && secretAccessKey != null) {
                builder.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKeyId, secretAccessKey)));
            }
            return builder;
        }
    }

    /**
     * Makes sure the bucket exists. A bucket that is already there is left alone, so keys that may not
     * create buckets work; it is created only when missing, and a concurrent creator winning is fine. A
     * refusal or an unreachable store fails with a message naming the bucket and the location.
     *
     * @param client the client
     * @param bucket the bucket
     * @param location the endpoint or AWS region, for the messages
     * @throws IllegalStateException if the bucket cannot be checked or created
     */
    static void ensureBucket(S3Client client, String bucket, String location) {
        try {
            client.headBucket(HeadBucketRequest.builder()
                                               .bucket(bucket)
                                               .build());
            return;
        } catch (NoSuchBucketException ex) {
            logger.debug("Bucket: [{}] is missing, creating it", LogSanitizer.sanitize(bucket), ex);
        } catch (S3Exception ex) {
            if (ex.statusCode() == 403) {
                // a store answers 403, not 404, on HeadBucket when the key lacks ListBucket
                throw new IllegalStateException("The configured credentials are not allowed to access S3 bucket [" + bucket + "] at ["
                        + location + "]: it may not exist, or the credentials may lack the permission to list it", ex);
            }
            throw ex;
        } catch (SdkClientException ex) {
            throw unreachable(location, ex);
        }
        try {
            client.createBucket(CreateBucketRequest.builder()
                                                   .bucket(bucket)
                                                   .build());
        } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException ex) {
            logger.debug("Bucket: [{}] already created", LogSanitizer.sanitize(bucket), ex);
        } catch (S3Exception ex) {
            if (ex.statusCode() == 403) {
                throw new IllegalStateException("S3 bucket [" + bucket + "] does not exist at [" + location
                        + "] and the configured credentials are not allowed to create it", ex);
            }
            throw ex;
        } catch (SdkClientException ex) {
            throw unreachable(location, ex);
        }
    }

    private static IllegalStateException unreachable(String location, SdkClientException ex) {
        return new IllegalStateException("The S3 store at [" + location + "] could not be reached", ex);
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
        S3Client client = buildClient(localstackUri.toString(), null, false, null, null);
        ensureBucket(client, bucket, localstackUri.toString());
        S3Facade.get()
                .setS3Client(client);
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
