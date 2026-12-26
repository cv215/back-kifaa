package com.kifaa.delivery.arrival;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Arrivée sur le lieu de livraison reçue de MyWakaCM : position, photo (preuve ON_SITE) et contrôles d'authenticité. */
@Entity
@Table(name = "delivery_arrivals")
public class DeliveryArrival {

    /** CONFIRMED : tous les contrôles passent, MyWakaCM a confirmé ; REVIEW : à examiner ; SUSPECT : au moins un contrôle bloquant échoue. */
    public enum Status { CONFIRMED, REVIEW, SUSPECT }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "transaction_id", nullable = false) private Long transactionId;
    @Column(name = "request_id", nullable = false) private Long requestId;
    @Column(name = "proof_id", nullable = false) private Long proofId;
    @Column(nullable = false) private double latitude;
    @Column(nullable = false) private double longitude;
    @Column(name = "accuracy_m", nullable = false) private double accuracyM;
    private Boolean mocked;
    private String address;
    @Column(name = "courier_name") private String courierName;
    @Column(name = "for_courier", nullable = false) private boolean forCourier;
    @Column(name = "taken_at", nullable = false) private Instant takenAt;
    @Column(name = "received_at", nullable = false) private Instant receivedAt;
    @Column(name = "wakacm_reference", nullable = false) private String wakacmReference;
    @Column(name = "wakacm_token_enc", nullable = false) private String wakacmTokenEnc;
    @Column(name = "photo_sha256", nullable = false) private String photoSha256;
    @Column(name = "verify_status", nullable = false) private String verifyStatus;
    @Column(name = "verify_checks") private String verifyChecks;
    @Column(name = "verified_at") private Instant verifiedAt;
    @Column(name = "verified_by") private Long verifiedBy;

    protected DeliveryArrival() {
    }

    public DeliveryArrival(Long transactionId, Long requestId, Long proofId, double latitude, double longitude, double accuracyM,
                           Boolean mocked, String address, String courierName, boolean forCourier, Instant takenAt,
                           Instant receivedAt, String wakacmReference, String wakacmTokenEnc, String photoSha256) {
        this.transactionId = transactionId;
        this.requestId = requestId;
        this.proofId = proofId;
        this.latitude = latitude;
        this.longitude = longitude;
        this.accuracyM = accuracyM;
        this.mocked = mocked;
        this.address = address;
        this.courierName = courierName;
        this.forCourier = forCourier;
        this.takenAt = takenAt;
        this.receivedAt = receivedAt;
        this.wakacmReference = wakacmReference;
        this.wakacmTokenEnc = wakacmTokenEnc;
        this.photoSha256 = photoSha256;
        this.verifyStatus = Status.REVIEW.name();
    }

    public void recordVerification(Status status, String checksJson, Instant at, Long by) {
        this.verifyStatus = status.name();
        this.verifyChecks = checksJson;
        this.verifiedAt = at;
        this.verifiedBy = by;
    }

    public Long getId() { return id; }
    public Long getTransactionId() { return transactionId; }
    public Long getRequestId() { return requestId; }
    public Long getProofId() { return proofId; }
    public double getLatitude() { return latitude; }
    public double getLongitude() { return longitude; }
    public double getAccuracyM() { return accuracyM; }
    public Boolean getMocked() { return mocked; }
    public String getAddress() { return address; }
    public String getCourierName() { return courierName; }
    public boolean isForCourier() { return forCourier; }
    public Instant getTakenAt() { return takenAt; }
    public Instant getReceivedAt() { return receivedAt; }
    public String getWakacmReference() { return wakacmReference; }
    public String getWakacmTokenEnc() { return wakacmTokenEnc; }
    public String getPhotoSha256() { return photoSha256; }
    public String getVerifyStatus() { return verifyStatus; }
    public String getVerifyChecks() { return verifyChecks; }
    public Instant getVerifiedAt() { return verifiedAt; }
    public Long getVerifiedBy() { return verifiedBy; }
}
