package com.kifaa.delivery.arrival;

import static org.assertj.core.api.Assertions.assertThat;

import com.kifaa.delivery.arrival.ArrivalService.Check;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArrivalVerdictTest {

    private static Check c(String code, String r) {
        return new Check(code, r, "");
    }

    @Test
    void confirmedOnlyWhenEverythingPassesAndWakacmConfirms() {
        var all = List.of(c("SIGNATURE", "PASS"), c("ACCURACY", "PASS"), c("MOCKED", "UNKNOWN"), c("FRESHNESS", "PASS"),
                c("WAKACM_CONFIRMED", "PASS"), c("WAKACM_PHOTO", "PASS"));
        assertThat(ArrivalService.verdict(all, true)).isEqualTo(DeliveryArrival.Status.CONFIRMED);
        assertThat(ArrivalService.verdict(all, false)).isEqualTo(DeliveryArrival.Status.REVIEW);
    }

    @Test
    void warningsNeedReviewAndAnyFailureIsSuspect() {
        assertThat(ArrivalService.verdict(List.of(c("ACCURACY", "WARN")), true)).isEqualTo(DeliveryArrival.Status.REVIEW);
        assertThat(ArrivalService.verdict(List.of(c("WAKACM_CONFIRMED", "UNKNOWN")), false)).isEqualTo(DeliveryArrival.Status.REVIEW);
        assertThat(ArrivalService.verdict(List.of(c("ACCURACY", "PASS"), c("MOCKED", "FAIL")), true))
                .isEqualTo(DeliveryArrival.Status.SUSPECT);
    }
}
