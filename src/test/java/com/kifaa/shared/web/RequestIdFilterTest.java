package com.kifaa.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    @Test
    void generatesIdVisibleInLogsAndResponse() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/x"), res,
                new MockFilterChain(new jakarta.servlet.http.HttpServlet() { }, (rq, rs, ch) -> seen.set(MDC.get("requestId"))));
        assertThat(seen.get()).matches("[0-9a-f]{16}");
        assertThat(res.getHeader("X-Request-Id")).isEqualTo(seen.get());
        assertThat(MDC.get("requestId")).isNull();   // nettoyé après la requête
    }

    @Test
    void keepsSafeProxyIdButRejectsInjection() throws Exception {
        MockHttpServletRequest ok = new MockHttpServletRequest("GET", "/");
        ok.addHeader("X-Request-Id", "0123456789abcdef0123456789abcdef");
        MockHttpServletResponse r1 = new MockHttpServletResponse();
        filter.doFilter(ok, r1, new MockFilterChain());
        assertThat(r1.getHeader("X-Request-Id")).isEqualTo("0123456789abcdef0123456789abcdef");

        MockHttpServletRequest bad = new MockHttpServletRequest("GET", "/");
        bad.addHeader("X-Request-Id", "abc\nFAKE LOG LINE");
        MockHttpServletResponse r2 = new MockHttpServletResponse();
        filter.doFilter(bad, r2, new MockFilterChain());
        assertThat(r2.getHeader("X-Request-Id")).matches("[0-9a-f]{16}");
    }
}
