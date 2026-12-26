package com.kifaa.delivery.arrival;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.shared.error.BusinessException;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Entrée serveur-à-serveur depuis MyWakaCM. Aucune session : chaque requête est signée
 * (HMAC-SHA256 du corps exact, horodatée, secret partagé connu des deux serveurs seulement).
 */
@RestController
@RequestMapping("/api/v1/integrations/wakacm")
public class WakacmIntegrationController {

    private static final Logger log = LoggerFactory.getLogger(WakacmIntegrationController.class);

    public record CheckResponse(String transactionReference, String supplierName, boolean forCourier, Instant expiresAt) {
    }

    private final ArrivalService service;
    private final WakacmProperties props;
    private final ObjectMapper json;
    private final Clock clock;

    public WakacmIntegrationController(ArrivalService service, WakacmProperties props, ObjectMapper json, Clock clock) {
        this.service = service;
        this.props = props;
        this.json = json;
        this.clock = clock;
    }

    @PostMapping("/arrival-requests/check")
    public CheckResponse check(@RequestHeader(value = WakacmSignature.TIMESTAMP_HEADER, required = false) String ts,
                               @RequestHeader(value = WakacmSignature.SIGNATURE_HEADER, required = false) String sig,
                               @RequestBody(required = false) byte[] body) {
        JsonNode n = authenticate("/api/v1/integrations/wakacm/arrival-requests/check", ts, sig, body);
        var info = service.describe(n.path("requestToken").asText(""));
        return new CheckResponse(info.transactionReference(), info.supplierName(), info.forCourier(), info.expiresAt());
    }

    @PostMapping("/arrivals")
    public ArrivalService.Received arrival(@RequestHeader(value = WakacmSignature.TIMESTAMP_HEADER, required = false) String ts,
                                           @RequestHeader(value = WakacmSignature.SIGNATURE_HEADER, required = false) String sig,
                                           @RequestBody(required = false) byte[] body) {
        JsonNode n = authenticate("/api/v1/integrations/wakacm/arrivals", ts, sig, body);
        Instant takenAt;
        try {
            takenAt = Instant.parse(n.path("takenAt").asText());
        } catch (Exception e) {
            throw BusinessException.badRequest("ARRIVAL_INCOMPLETE", "Missing proof data");
        }
        if (!n.path("lat").isNumber() || !n.path("lon").isNumber() || !n.path("accuracyM").isNumber()) {
            throw BusinessException.badRequest("ARRIVAL_INCOMPLETE", "Missing proof data");
        }
        var in = new ArrivalService.Incoming(text(n, "requestToken"), text(n, "proofToken"), text(n, "reference"),
                n.get("lat").asDouble(), n.get("lon").asDouble(), n.get("accuracyM").asDouble(),
                n.hasNonNull("mocked") ? n.get("mocked").asBoolean() : null, text(n, "address"), takenAt,
                text(n, "courierName"), text(n, "photoBase64"), text(n, "photoSha256"));
        DeliveryArrival a = service.receive(in);
        String status = a.getVerifyStatus();
        // Contrôle croisé immédiat auprès de MyWakaCM (la preuve est déjà enregistrée chez lui).
        try {
            status = service.verify(a.getId(), null).getVerifyStatus();
        } catch (RuntimeException e) {
            log.info("Contrôle MyWakaCM différé pour l'arrivée {} ({}).", a.getId(), e.getClass().getSimpleName());
        }
        return new ArrivalService.Received(in.reference(), a.getId(), status);
    }

    private JsonNode authenticate(String path, String ts, String sig, byte[] body) {
        if (!props.ready()) {
            throw new BusinessException("WAKACM_NOT_CONFIGURED", HttpStatus.SERVICE_UNAVAILABLE, "MyWakaCM link is not configured");
        }
        byte[] b = body == null ? new byte[0] : body;
        if (!WakacmSignature.verify(props.sharedSecret(), ts, sig, "POST", path, b, Instant.now(clock).getEpochSecond())) {
            throw new BusinessException("BAD_SIGNATURE", HttpStatus.UNAUTHORIZED, "Invalid signature");
        }
        try {
            return json.readTree(b);
        } catch (IOException e) {
            throw BusinessException.badRequest("BAD_REQUEST", "Invalid JSON");
        }
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asText() : null;
    }
}
