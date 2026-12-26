package com.kifaa.delivery.arrival;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Lecture d'une preuve de position directement auprès de MyWakaCM (adresses publiques /proofs/{jeton}), pour comparer
 * ce que KIFAA a reçu avec ce que MyWakaCM a réellement enregistré.
 */
@Component
public class WakacmClient {

    /** Réponse de MyWakaCM : found=false si la preuve a expiré (72 h), a été retirée ou n'existe pas. */
    public record RemoteProof(boolean found, JsonNode view, byte[] photo) {
    }

    private final WakacmProperties props;
    private final ObjectMapper json;
    private final HttpClient http;

    public WakacmClient(WakacmProperties props, ObjectMapper json) {
        this.props = props;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(props.timeoutSeconds()))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public RemoteProof fetch(String proofToken) throws IOException, InterruptedException {
        String base = props.apiUrl().replaceAll("/+$", "") + "/proofs/" + URLEncoder.encode(proofToken, StandardCharsets.UTF_8);
        HttpResponse<byte[]> view = get(base);
        if (view.statusCode() == 404 || view.statusCode() == 410) {
            return new RemoteProof(false, null, null);
        }
        if (view.statusCode() / 100 != 2) {
            throw new IOException("MyWakaCM HTTP " + view.statusCode());
        }
        HttpResponse<byte[]> photo = get(base + "/photo");
        return new RemoteProof(true, json.readTree(view.body()), photo.statusCode() / 100 == 2 ? photo.body() : null);
    }

    private HttpResponse<byte[]> get(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(props.timeoutSeconds()))
                .header("Accept", "application/json, image/*").GET().build();
        return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
    }
}
