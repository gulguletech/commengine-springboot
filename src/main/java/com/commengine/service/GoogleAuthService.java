package com.commengine.service;

import com.commengine.common.ApiException;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.List;

/** Checks the ID token the app gets from Google: signature, expiry, issuer and audience. */
@Service
public class GoogleAuthService {

    public record GoogleUser(String sub, String email, String name) {}

    private final String clientId;
    private final GoogleIdTokenVerifier verifier;

    public GoogleAuthService(@Value("${app.google.client-id:}") String clientId) {
        this.clientId = clientId.trim();
        this.verifier = new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), GsonFactory.getDefaultInstance())
                .setAudience(List.of(this.clientId))
                .build();
    }

    public GoogleUser verify(String idToken) {
        if (clientId.isEmpty()) {
            throw new ApiException("Google sign-in is not configured", HttpStatus.SERVICE_UNAVAILABLE);
        }
        GoogleIdToken token;
        try {
            token = verifier.verify(idToken);
        } catch (Exception e) {
            token = null;
        }
        if (token == null || !Boolean.TRUE.equals(token.getPayload().getEmailVerified())) {
            throw new ApiException("Google sign-in failed, please try again", HttpStatus.UNAUTHORIZED);
        }
        GoogleIdToken.Payload p = token.getPayload();
        return new GoogleUser(p.getSubject(), p.getEmail(), (String) p.get("name"));
    }
}
