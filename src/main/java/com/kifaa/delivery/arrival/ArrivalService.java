package com.kifaa.delivery.arrival;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.delivery.DeliveryEvent;
import com.kifaa.delivery.DeliveryEventRepository;
import com.kifaa.delivery.DeliveryProof;
import com.kifaa.delivery.DeliveryProofRepository;
import com.kifaa.document.FileValidator;
import com.kifaa.document.StorageService;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.notification.UserNotifier;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.DataEncryptionService;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.repository.TransactionRepository;
import com.kifaa.transaction.service.TransactionService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Arrivée sur le lieu de livraison, partagée depuis MyWakaCM.
 * <ol>
 *   <li>Le fournisseur crée une demande à usage unique (pour lui-même ou pour son livreur) : un lien MyWakaCM.</li>
 *   <li>Sur place, MyWakaCM prend la position GPS du moment et une photo à l'instant, enregistre sa preuve, puis
 *       l'envoie au serveur KIFAA par une requête signée (HMAC). KIFAA garde sa propre copie chiffrée de la photo.</li>
 *   <li>KIFAA contrôle aussitôt la cohérence, puis relit la preuve chez MyWakaCM : position, heure et empreinte de la
 *       photo doivent être identiques. Un administrateur peut relancer ce contrôle tant que MyWakaCM garde la preuve (72 h).</li>
 * </ol>
 */
@Service
public class ArrivalService {

    private static final Logger log = LoggerFactory.getLogger(ArrivalService.class);
    /** Au-delà, la position ne dit plus précisément où se trouvait la personne. */
    static final double GOOD_ACCURACY_M = 30;
    static final double MAX_ACCURACY_M = 100;
    /** Délai normal entre la photo et sa réception par KIFAA. */
    static final Duration FRESH = Duration.ofMinutes(5);
    static final Duration LATE = Duration.ofMinutes(15);
    static final int MAX_REQUESTS_PER_DAY = 10;
    static final Duration WAKACM_LIFETIME = Duration.ofHours(72);

    /** Un contrôle : PASS, WARN, FAIL ou UNKNOWN (non mesurable, ex. position simulée depuis un navigateur). */
    public record Check(String code, String result, String detail) {
    }

    public record Created(String url, Instant expiresAt) {
    }

    public record RequestInfo(String transactionReference, String supplierName, boolean forCourier, Instant expiresAt) {
    }

    /** Données envoyées par MyWakaCM (requête signée). */
    public record Incoming(String requestToken, String proofToken, String reference, double lat, double lon, double accuracyM,
                           Boolean mocked, String address, Instant takenAt, String courierName, String photoBase64,
                           String photoSha256) {
    }

    public record Received(String transactionReference, Long arrivalId, String status) {
    }

    private final WakacmProperties props;
    private final KifaaProperties kifaa;
    private final ArrivalRequestRepository requests;
    private final DeliveryArrivalRepository arrivals;
    private final TransactionRepository transactions;
    private final TransactionService txService;
    private final DeliveryProofRepository proofs;
    private final DeliveryEventRepository events;
    private final StorageService storage;
    private final DataEncryptionService crypto;
    private final UserProfileRepository profiles;
    private final UserNotifier notifier;
    private final AuditService audit;
    private final WakacmClient client;
    private final ObjectMapper json;
    private final Clock clock;

    public ArrivalService(WakacmProperties props, KifaaProperties kifaa, ArrivalRequestRepository requests,
                          DeliveryArrivalRepository arrivals, TransactionRepository transactions, TransactionService txService,
                          DeliveryProofRepository proofs, DeliveryEventRepository events, StorageService storage,
                          DataEncryptionService crypto, UserProfileRepository profiles, UserNotifier notifier,
                          AuditService audit, WakacmClient client, ObjectMapper json, Clock clock) {
        this.props = props;
        this.kifaa = kifaa;
        this.requests = requests;
        this.arrivals = arrivals;
        this.transactions = transactions;
        this.txService = txService;
        this.proofs = proofs;
        this.events = events;
        this.storage = storage;
        this.crypto = crypto;
        this.profiles = profiles;
        this.notifier = notifier;
        this.audit = audit;
        this.client = client;
        this.json = json;
        this.clock = clock;
    }

    public boolean available() {
        return props.ready();
    }

    // ---------- Fournisseur ----------

    /** Lien MyWakaCM à usage unique : pour le fournisseur lui-même ou pour son livreur. */
    @Transactional
    public Created createRequest(Long actorId, Long txId, boolean forCourier) {
        requireReady();
        Transaction tx = transactions.lockById(txId)
                .orElseThrow(() -> BusinessException.notFound("TRANSACTION_NOT_FOUND", "Not found"));
        if (!tx.isParty(actorId)) {
            throw BusinessException.notFound("TRANSACTION_NOT_FOUND", "Not found");
        }
        if (!tx.isSupplier(actorId)) {
            throw BusinessException.forbidden("SUPPLIER_ONLY", "Only the supplier can share the arrival");
        }
        requireDeliveryStage(tx);
        Instant now = Instant.now(clock);
        if (requests.countByTransactionIdAndCreatedAtAfter(tx.getId(), now.minus(Duration.ofDays(1))) >= MAX_REQUESTS_PER_DAY) {
            throw BusinessException.unprocessable("TOO_MANY_ARRIVAL_REQUESTS", "Too many arrival links today for this transaction");
        }
        String token = Hashing.randomToken(32);
        Instant expires = now.plus(Duration.ofHours(props.requestHours()));
        ArrivalRequest r = requests.save(new ArrivalRequest(tx.getId(), Hashing.sha256Hex(token), actorId, forCourier, expires, now));
        audit.log(actorId, "TX_ARRIVAL_LINK_CREATED", "Transaction", tx.getId(), "request=" + r.getId() + (forCourier ? " courier" : ""));
        String url = props.frontendUrl().replaceAll("/+$", "") + "/livraison-kifaa?demande="
                + URLEncoder.encode(token, StandardCharsets.UTF_8) + "&ref=" + URLEncoder.encode(tx.getReference(), StandardCharsets.UTF_8);
        return new Created(url, expires);
    }

    @Transactional(readOnly = true)
    public List<DeliveryArrival> list(Long userId, boolean canReadAll, Long txId) {
        Transaction tx = txService.getAsParty(userId, txId, canReadAll);
        return arrivals.findByTransactionIdOrderByIdAsc(tx.getId());
    }

    // ---------- MyWakaCM (requêtes signées) ----------

    /** MyWakaCM affiche la transaction concernée avant que le livreur ne prenne la photo. */
    @Transactional(readOnly = true)
    public RequestInfo describe(String requestToken) {
        ArrivalRequest r = requests.findByTokenHash(Hashing.sha256Hex(nonNull(requestToken)))
                .filter(x -> x.usable(Instant.now(clock)))
                .orElseThrow(() -> BusinessException.notFound("ARRIVAL_REQUEST_INVALID", "Link expired, already used or unknown"));
        Transaction tx = transactions.findById(r.getTransactionId()).orElseThrow();
        requireDeliveryStage(tx);
        return new RequestInfo(tx.getReference(), name(tx.getSupplierUserId()), r.isForCourier(), r.getExpiresAt());
    }

    @Transactional
    public DeliveryArrival receive(Incoming in) {
        Instant now = Instant.now(clock);
        ArrivalRequest r = requests.lockByTokenHash(Hashing.sha256Hex(nonNull(in.requestToken())))
                .orElseThrow(() -> BusinessException.notFound("ARRIVAL_REQUEST_INVALID", "Link expired, already used or unknown"));
        if (!r.usable(now)) {
            throw BusinessException.conflict("ARRIVAL_REQUEST_INVALID", "Link expired, already used or unknown");
        }
        Transaction tx = transactions.lockById(r.getTransactionId()).orElseThrow();
        requireDeliveryStage(tx);
        if (in.proofToken() == null || in.proofToken().isBlank() || in.reference() == null || in.takenAt() == null) {
            throw BusinessException.badRequest("ARRIVAL_INCOMPLETE", "Missing proof data");
        }
        if (in.lat() < -90 || in.lat() > 90 || in.lon() < -180 || in.lon() > 180 || (in.lat() == 0 && in.lon() == 0)) {
            throw BusinessException.badRequest("POSITION_INVALID", "Invalid position");
        }
        if (in.accuracyM() <= 0 || in.accuracyM() > MAX_ACCURACY_M) {
            throw BusinessException.badRequest("POSITION_NOT_PRECISE", "Position not precise enough");
        }
        byte[] photo;
        try {
            photo = Base64.getDecoder().decode(nonNull(in.photoBase64()));
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("PHOTO_INVALID", "Invalid photo");
        }
        if (photo.length == 0 || photo.length > kifaa.storage().maxUploadBytes()) {
            throw BusinessException.badRequest("PHOTO_INVALID", "Invalid photo");
        }
        String sha = Hashing.sha256Hex(photo);
        if (in.photoSha256() == null || !Hashing.constantTimeEquals(sha, in.photoSha256().toLowerCase())) {
            throw BusinessException.badRequest("PHOTO_ALTERED", "Photo does not match its fingerprint");
        }
        if (proofs.countByTransactionId(tx.getId()) >= TransactionService.MAX_PROOFS) {
            throw BusinessException.unprocessable("TOO_MANY_PROOFS", "Maximum number of proofs reached");
        }
        String type = FileValidator.detectImageType(photo, kifaa.storage().maxUploadBytes());

        String key = "delivery/" + tx.getId() + "/" + UUID.randomUUID();
        storage.putEncrypted(key, photo);
        deleteIfRolledBack(key);
        String courier = clip(in.courierName(), 120);
        String note = "MyWakaCM " + clip(in.reference(), 40) + (in.address() != null ? " — " + clip(in.address(), 400) : "");
        DeliveryProof proof = proofs.save(new DeliveryProof(tx.getId(), DeliveryProof.Kind.ON_SITE, clip(note, 500), key,
                "arrivee-" + tx.getReference() + ".jpg", type, photo.length, sha, r.getCreatedBy(), now));
        r.markUsed(now);
        DeliveryArrival a = arrivals.save(new DeliveryArrival(tx.getId(), r.getId(), proof.getId(), in.lat(), in.lon(),
                Math.round(in.accuracyM() * 10) / 10.0, in.mocked(), clip(in.address(), 300), courier, r.isForCourier(),
                in.takenAt(), now, clip(in.reference(), 40), crypto.encrypt(in.proofToken()), sha));
        List<Check> checks = localChecks(a, tx);
        a.recordVerification(verdict(checks, false), write(checks), now, null);

        events.save(new DeliveryEvent(tx.getId(), "ON_SITE", r.getCreatedBy(), a.getAddress(), now));
        audit.log(r.getCreatedBy(), "TX_ARRIVAL_RECEIVED", "Transaction", tx.getId(), "arrival=" + a.getId() + " ref=" + a.getWakacmReference());
        String where = a.getAddress() != null ? a.getAddress() : String.format(java.util.Locale.ROOT, "%.5f, %.5f", a.getLatitude(), a.getLongitude());
        String who = courier != null && r.isForCourier() ? "Le livreur (" + courier + ")" : "Le fournisseur";
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Le livreur est arrivé / Delivery person has arrived",
                tx.getReference() + " : " + who + " indique être arrivé au lieu de livraison (" + where + "). "
                        + "Position et photo du lieu disponibles dans la transaction.");
        if (r.isForCourier()) {
            notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getSupplierUserId(), "Arrivée de votre livreur / Your courier has arrived",
                    tx.getReference() + " : position et photo du lieu reçues (" + where + ").");
        }
        return a;
    }

    // ---------- Contrôle d'authenticité ----------

    /**
     * Relit la preuve chez MyWakaCM et compare tout (position, précision, heure, référence, empreinte de la photo).
     * byStaff null : contrôle automatique à la réception.
     */
    @Transactional
    public DeliveryArrival verify(Long arrivalId, Long byStaff) {
        DeliveryArrival a = arrivals.findById(arrivalId)
                .orElseThrow(() -> BusinessException.notFound("ARRIVAL_NOT_FOUND", "Not found"));
        Transaction tx = transactions.findById(a.getTransactionId()).orElseThrow();
        Instant now = Instant.now(clock);
        List<Check> checks = localChecks(a, tx);
        boolean remoteOk = false;
        try {
            WakacmClient.RemoteProof remote = client.fetch(crypto.decrypt(a.getWakacmTokenEnc()));
            if (!remote.found()) {
                boolean expired = now.isAfter(a.getTakenAt().plus(WAKACM_LIFETIME));
                checks.add(new Check("WAKACM_CONFIRMED", expired ? "WARN" : "FAIL", expired
                        ? "Preuve expirée chez MyWakaCM (conservée 72 h) : seuls les contrôles enregistrés restent disponibles."
                        : "MyWakaCM ne connaît pas cette preuve ou elle a été retirée avant 72 h."));
            } else {
                JsonNode v = remote.view();
                List<String> diffs = new ArrayList<>();
                if (Math.abs(v.path("lat").asDouble() - a.getLatitude()) > 1e-6 || Math.abs(v.path("lon").asDouble() - a.getLongitude()) > 1e-6) {
                    diffs.add("position");
                }
                if (Math.abs(v.path("accuracyM").asDouble() - a.getAccuracyM()) > 0.2) {
                    diffs.add("précision");
                }
                if (!a.getWakacmReference().equals(v.path("reference").asText())) {
                    diffs.add("référence");
                }
                Instant remoteTaken = parse(v.path("takenAt").asText(null));
                if (remoteTaken == null || Duration.between(remoteTaken, a.getTakenAt()).abs().toSeconds() > 2) {
                    diffs.add("heure");
                }
                Boolean remoteMocked = v.hasNonNull("mocked") ? v.get("mocked").asBoolean() : null;
                if (!java.util.Objects.equals(remoteMocked, a.getMocked())) {
                    diffs.add("position simulée");
                }
                remoteOk = diffs.isEmpty();
                checks.add(new Check("WAKACM_CONFIRMED", remoteOk ? "PASS" : "FAIL", remoteOk
                        ? "MyWakaCM confirme la position, la précision, l'heure et la référence " + a.getWakacmReference() + "."
                        : "Différence avec MyWakaCM : " + String.join(", ", diffs) + "."));
                if (remote.photo() == null) {
                    checks.add(new Check("WAKACM_PHOTO", "WARN", "Photo non disponible chez MyWakaCM."));
                    remoteOk = false;
                } else {
                    boolean same = Hashing.sha256Hex(remote.photo()).equals(a.getPhotoSha256());
                    checks.add(new Check("WAKACM_PHOTO", same ? "PASS" : "FAIL", same
                            ? "La photo reçue est identique à celle prise dans MyWakaCM."
                            : "La photo reçue diffère de celle enregistrée par MyWakaCM."));
                    remoteOk &= same;
                }
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.info("Vérification MyWakaCM indisponible ({}).", e.getClass().getSimpleName());
            checks.add(new Check("WAKACM_CONFIRMED", "UNKNOWN", "MyWakaCM ne répond pas pour le moment : réessayez plus tard."));
        }
        DeliveryArrival.Status status = verdict(checks, remoteOk);
        a.recordVerification(status, write(checks), now, byStaff);
        if (byStaff != null) {
            audit.log(byStaff, "TX_ARRIVAL_VERIFIED", "Transaction", tx.getId(), "arrival=" + a.getId() + " status=" + status);
        }
        return a;
    }

    public List<Check> checks(DeliveryArrival a) {
        if (a.getVerifyChecks() == null) {
            return List.of();
        }
        try {
            return List.of(json.readValue(a.getVerifyChecks(), Check[].class));
        } catch (Exception e) {
            return List.of();
        }
    }

    /** Contrôles faits avec les seules données reçues. */
    List<Check> localChecks(DeliveryArrival a, Transaction tx) {
        List<Check> c = new ArrayList<>();
        c.add(new Check("SIGNATURE", "PASS", "Reçu directement du serveur MyWakaCM (requête signée) : ni le livreur ni un tiers ne peut l'avoir modifié en route."));
        c.add(new Check("REQUEST", "PASS", "Lien à usage unique créé par le fournisseur pour cette transaction, utilisé une seule fois."));
        double acc = a.getAccuracyM();
        c.add(new Check("ACCURACY", acc <= GOOD_ACCURACY_M ? "PASS" : acc <= MAX_ACCURACY_M ? "WARN" : "FAIL",
                String.format(java.util.Locale.ROOT, "Précision du GPS : ± %.0f m.", acc)));
        Boolean mocked = a.getMocked();
        c.add(new Check("MOCKED", mocked == null ? "UNKNOWN" : mocked ? "FAIL" : "PASS", mocked == null
                ? "Position simulée non détectable depuis un navigateur (détectée seulement par l'application Android)."
                : mocked ? "Le téléphone signale une position simulée (fausse position GPS)." : "Le téléphone ne signale aucune position simulée."));
        Duration delay = Duration.between(a.getTakenAt(), a.getReceivedAt());
        boolean future = delay.isNegative() && delay.abs().toSeconds() > 120;
        long min = Math.max(0, delay.toMinutes());
        c.add(new Check("FRESHNESS", future ? "FAIL" : delay.compareTo(FRESH) <= 0 ? "PASS" : delay.compareTo(LATE) <= 0 ? "WARN" : "FAIL",
                future ? "Heure de la photo postérieure à sa réception : horloge incohérente."
                        : "Photo et position reçues " + (min == 0 ? "moins d'une minute" : min + " min") + " après avoir été prises."));
        c.add(new Check("PHOTO_HASH", "PASS", "Empreinte SHA-256 de la photo vérifiée à la réception."));
        return c;
    }

    static DeliveryArrival.Status verdict(List<Check> checks, boolean remoteConfirmed) {
        if (checks.stream().anyMatch(c -> "FAIL".equals(c.result()))) {
            return DeliveryArrival.Status.SUSPECT;
        }
        boolean clean = checks.stream().allMatch(c -> "PASS".equals(c.result()) || ("UNKNOWN".equals(c.result()) && "MOCKED".equals(c.code())));
        return clean && remoteConfirmed ? DeliveryArrival.Status.CONFIRMED : DeliveryArrival.Status.REVIEW;
    }

    // ---------- Interne ----------

    private void requireReady() {
        if (!props.ready()) {
            throw BusinessException.unprocessable("WAKACM_NOT_CONFIGURED", "MyWakaCM link is not configured");
        }
    }

    private static void requireDeliveryStage(Transaction tx) {
        TransactionStatus st = tx.getStatus();
        if (st != TransactionStatus.FUNDED && st != TransactionStatus.SHIPPED) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Arrival can only be shared during delivery");
        }
    }

    private String name(Long userId) {
        return profiles.findByUserId(userId).map(UserProfile::displayName).orElse(null);
    }

    private String write(List<Check> checks) {
        try {
            return json.writeValueAsString(checks);
        } catch (Exception e) {
            return "[]";
        }
    }

    private static Instant parse(String s) {
        try {
            return s == null ? null : Instant.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String clip(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private void deleteIfRolledBack(String key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    try {
                        storage.delete(key);
                    } catch (RuntimeException e) {
                        log.warn("Could not delete rolled-back arrival photo: {}", e.getMessage());
                    }
                }
            }
        });
    }
}
