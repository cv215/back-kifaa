package com.kifaa.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayOutputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.env.MockEnvironment;

class MailNotificationSenderTest {

    private final JavaMailSender mail = mock(JavaMailSender.class);
    private final DevLogNotificationSender dev = mock(DevLogNotificationSender.class);

    @SuppressWarnings("unchecked")
    private MailNotificationSender sender(String... profiles) {
        when(mail.createMimeMessage()).thenAnswer(i -> new MimeMessage(Session.getInstance(new Properties())));
        ObjectProvider<DevLogNotificationSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(profiles.length == 0 ? dev : null);
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profiles);
        return new MailNotificationSender(mail, provider, env, "", "KIFAA", "kifaa-sender@example.test");
    }

    @Test
    void sendsRealEmailWithTextAndHtml() throws Exception {
        sender().sendEmail("client@example.com", "KIFAA - code de vérification", "KIFAA : votre code est 123456 (valable 10 min).");
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        MimeMessage m = sent.getValue();
        assertThat(((InternetAddress) m.getFrom()[0]).getAddress()).isEqualTo("kifaa-sender@example.test");
        assertThat(((InternetAddress) m.getFrom()[0]).getPersonal()).isEqualTo("KIFAA");
        assertThat(m.getAllRecipients()[0].toString()).isEqualTo("client@example.com");
        assertThat(m.getSubject()).isEqualTo("KIFAA - code de vérification");
        assertThat(m.getContent()).isInstanceOf(Multipart.class);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        m.writeTo(raw);
        assertThat(raw.toString()).contains("123456");
    }

    @Test
    void htmlHighlightsCodeAndEscapesText() {
        String html = MailNotificationSender.html("Code", "votre code est 654321 <script>");
        assertThat(html).contains(">654321</span>").contains("&lt;script&gt;").doesNotContain("<script>");
    }

    @Test
    void devFallsBackToLogWhenSmtpFails() {
        MailNotificationSender s = sender();
        doThrow(new MailSendException("auth failed")).when(mail).send(any(MimeMessage.class));
        s.sendEmail("client@example.com", "Sujet", "corps");
        verify(dev).sendEmail("client@example.com", "Sujet", "corps");
    }

    @Test
    void prodFailsLoudlyWhenSmtpFails() {
        MailNotificationSender s = sender("prod");
        doThrow(new MailSendException("auth failed")).when(mail).send(any(MimeMessage.class));
        assertThatThrownBy(() -> s.sendEmail("client@example.com", "Sujet", "corps")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void masksAddressInLogs() {
        assertThat(MailNotificationSender.mask("tests@example.test")).isEqualTo("t***@example.test");
    }
}
