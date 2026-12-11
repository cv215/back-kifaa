package com.kifaa.document;

import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.DataEncryptionService;
import java.net.URI;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * Stockage objet privé compatible S3 (MinIO en développement).
 * Les fichiers sont chiffrés côté application (AES-256-GCM) AVANT l'envoi : même un accès
 * au bucket ne donne pas accès au contenu des pièces d'identité.
 */
@Service
public class StorageService {

    private final S3Client s3;
    private final String bucket;
    private final DataEncryptionService crypto;
    private volatile boolean bucketChecked;

    public StorageService(KifaaProperties props, DataEncryptionService crypto) {
        var st = props.storage();
        this.bucket = st.bucket();
        this.crypto = crypto;
        this.s3 = S3Client.builder()
                .endpointOverride(URI.create(st.endpoint()))
                .region(Region.of(st.region()))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(st.accessKey(), st.secretKey())))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                // Sommes de contrôle seulement quand l'opération l'exige : compatibilité avec les stockages S3 hors AWS
                // (Cloudflare R2, Backblaze B2, MinIO), qui refusent parfois les en-têtes ajoutés par défaut depuis le SDK 2.30.
                .requestChecksumCalculation(software.amazon.awssdk.core.checksums.RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(software.amazon.awssdk.core.checksums.ResponseChecksumValidation.WHEN_REQUIRED)
                .build();
    }

    public void putEncrypted(String key, byte[] content) {
        ensureBucket();
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType("application/octet-stream").build(),
                RequestBody.fromBytes(crypto.encryptBytes(content)));
    }

    public byte[] getDecrypted(String key) {
        return crypto.decryptBytes(s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray());
    }

    public void delete(String key) {
        s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    private void ensureBucket() {
        if (bucketChecked) {
            return;
        }
        synchronized (this) {
            try {
                s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            } catch (NoSuchBucketException e) {
                s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            }
            bucketChecked = true;
        }
    }
}
