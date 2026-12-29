package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.CompleteProfileRequest;
import com.commengine.entity.User;
import com.commengine.repository.UserRepository;
import com.commengine.security.JwtService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final JwtService jwtService;
    private final Msg91Service msg91Service;
    private final PublicIdService publicIdService;

    private final GoogleAuthService googleAuthService;

    public AuthService(UserRepository userRepository, JwtService jwtService, Msg91Service msg91Service,
                       PublicIdService publicIdService, GoogleAuthService googleAuthService) {
        this.googleAuthService = googleAuthService;
        this.publicIdService = publicIdService;
        this.userRepository = userRepository;
        this.jwtService = jwtService;
        this.msg91Service = msg91Service;
    }

    @Transactional
    public Map<String, Object> verifyWidgetToken(String accessToken) {
        Msg91Service.VerifyResult result = msg91Service.verifyWidgetAccessToken(accessToken);
        if (!result.success()) {
            throw new ApiException(result.error() != null ? result.error() : "OTP verification failed", HttpStatus.UNAUTHORIZED);
        }

        String phone = result.phone();
        User existingUser = userRepository.findByPhone(phone).orElse(null);

        if (existingUser != null) return signIn(existingUser);

        Map<String, Object> data = new LinkedHashMap<>();
        String tempToken = jwtService.signTempToken(phone);
        data.put("newUser", true);
        data.put("tempToken", tempToken);
        return data;
    }

    @Transactional
    public Map<String, Object> signInWithGoogle(String idToken) {
        GoogleAuthService.GoogleUser google = googleAuthService.verify(idToken);
        User existingUser = userRepository.findByGoogleSub(google.sub()).orElse(null);
        if (existingUser != null) return signIn(existingUser);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("newUser", true);
        data.put("tempToken", jwtService.signGoogleTempToken(google.sub(), google.email()));
        data.put("name", google.name());
        return data;
    }

    private Map<String, Object> signIn(User user) {
        if (user.isBanned()) {
            throw new ApiException("Your account has been suspended", HttpStatus.FORBIDDEN,
                    java.util.Map.of("code", "ACCOUNT_BANNED"));
        }
        if (user.getPublicId() == null) user.setPublicId(publicIdService.generate());
        user.setOnline(true);
        user.setLastSeen(Instant.now());
        userRepository.save(user);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("newUser", false);
        data.put("token", jwtService.signAuthToken(user.getId()));
        data.put("user", com.commengine.dto.DtoMapper.userFull(user));
        return data;
    }

    /** Exactly one of phone / googleSub is set, taken from the verified temp token. */
    @Transactional
    public Map<String, Object> completeProfile(String phone, String googleSub, String email, CompleteProfileRequest req) {
        var existing = googleSub != null ? userRepository.findByGoogleSub(googleSub) : userRepository.findByPhone(phone);
        if (existing.isPresent()) {
            throw ApiException.conflict("User already registered, please login instead");
        }

        User user = new User();
        user.setPhone(phone);
        user.setGoogleSub(googleSub);
        user.setEmail(email);
        user.setName(req.getName());
        user.setAge(req.getAge());
        user.setGender(req.getGender());
        user.setBio(req.getBio());
        if (req.getLanguages() != null) user.applyLanguages(com.commengine.util.Catalog.languages(req.getLanguages()));
        else user.applyLanguages(com.commengine.util.Catalog.languages(java.util.Collections.singletonList(req.getLanguage())));
        user.setPublicId(publicIdService.generate());
        user.setVerified(true);
        user.setOnline(true);
        userRepository.save(user);

        String token = jwtService.signAuthToken(user.getId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", token);
        data.put("user", com.commengine.dto.DtoMapper.userFull(user));
        return data;
    }
}
