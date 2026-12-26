package com.kifaa.delivery.arrival;

import com.kifaa.identityaccess.security.CurrentUser;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Arrivée au lieu de livraison (position + photo partagées depuis MyWakaCM). */
@RestController
public class ArrivalController {

    public record CreateRequest(boolean forCourier) {
    }

    public record LinkResponse(String url, Instant expiresAt) {
    }

    public record ArrivalView(Long id, Long proofId, double latitude, double longitude, double accuracyM, Boolean mocked,
                              String address, String courierName, boolean forCourier, Instant takenAt, Instant receivedAt,
                              String wakacmReference, String status, Instant verifiedAt, boolean verifiedByStaff,
                              List<ArrivalService.Check> checks) {
    }

    public record Overview(boolean available, List<ArrivalView> arrivals) {
    }

    private final ArrivalService service;

    public ArrivalController(ArrivalService service) {
        this.service = service;
    }

    @PostMapping("/api/v1/transactions/{id}/arrival-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public LinkResponse create(@PathVariable Long id, @RequestBody(required = false) CreateRequest r) {
        var c = service.createRequest(CurrentUser.id(), id, r != null && r.forCourier());
        return new LinkResponse(c.url(), c.expiresAt());
    }

    @GetMapping("/api/v1/transactions/{id}/arrivals")
    public Overview list(@PathVariable Long id) {
        var me = CurrentUser.get();
        return new Overview(service.available(),
                service.list(me.id(), me.hasPermission("TX_READ_ALL"), id).stream().map(this::view).toList());
    }

    @PostMapping("/api/v1/admin/arrivals/{arrivalId}/verify")
    @PreAuthorize("hasAuthority('TX_READ_ALL') or hasAuthority('DISPUTE_MANAGE')")
    public ArrivalView verify(@PathVariable Long arrivalId) {
        return view(service.verify(arrivalId, CurrentUser.id()));
    }

    private ArrivalView view(DeliveryArrival a) {
        return new ArrivalView(a.getId(), a.getProofId(), a.getLatitude(), a.getLongitude(), a.getAccuracyM(), a.getMocked(),
                a.getAddress(), a.getCourierName(), a.isForCourier(), a.getTakenAt(), a.getReceivedAt(), a.getWakacmReference(),
                a.getVerifyStatus(), a.getVerifiedAt(), a.getVerifiedBy() != null, service.checks(a));
    }
}
