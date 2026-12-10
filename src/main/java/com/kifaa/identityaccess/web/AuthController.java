package com.kifaa.identityaccess.web;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.web.AuthDtos.ChangePasswordRequest;
import com.kifaa.identityaccess.web.AuthDtos.DeviceVerifyRequest;
import com.kifaa.identityaccess.web.AuthDtos.ForgotPasswordRequest;
import com.kifaa.identityaccess.web.AuthDtos.ForgotPasswordResponse;
import com.kifaa.identityaccess.web.AuthDtos.LoginRequest;
import com.kifaa.identityaccess.web.AuthDtos.LoginResponse;
import com.kifaa.identityaccess.web.AuthDtos.OtpSendRequest;
import com.kifaa.identityaccess.web.AuthDtos.OtpVerifyRequest;
import com.kifaa.identityaccess.web.AuthDtos.RefreshRequest;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import com.kifaa.identityaccess.web.AuthDtos.ResetPasswordRequest;
import com.kifaa.identityaccess.web.AuthDtos.TokenResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth")
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse register(@Valid @RequestBody RegisterRequest r, HttpServletRequest req) {
        return auth.register(r, req.getRemoteAddr(), req.getHeader("User-Agent"));
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest r, HttpServletRequest req) {
        return auth.login(r, req.getRemoteAddr(), req.getHeader("User-Agent"));
    }

    @PostMapping("/device/verify")
    public TokenResponse verifyDevice(@Valid @RequestBody DeviceVerifyRequest r, HttpServletRequest req) {
        return auth.verifyDevice(r, req.getRemoteAddr(), req.getHeader("User-Agent"));
    }

    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest r) {
        return auth.refresh(r.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout() {
        auth.logout(CurrentUser.get().sessionId());
    }

    @PostMapping("/logout-all")
    public Map<String, Integer> logoutAll() {
        return Map.of("revokedSessions", auth.logoutAll(CurrentUser.id()));
    }

    @PostMapping("/change-password")
    public TokenResponse changePassword(@Valid @RequestBody ChangePasswordRequest r) {
        var u = CurrentUser.get();
        return auth.changePassword(u.id(), u.sessionId(), r);
    }

    /** Toujours 202, que le compte existe ou non (pas d'énumération des comptes). */
    @PostMapping("/password/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ForgotPasswordResponse forgotPassword(@Valid @RequestBody ForgotPasswordRequest r) {
        return auth.requestPasswordReset(r.identifier());
    }

    @PostMapping("/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@Valid @RequestBody ResetPasswordRequest r) {
        auth.resetPassword(r);
    }

    @PostMapping("/otp/send")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void sendOtp(@Valid @RequestBody OtpSendRequest r) {
        auth.sendVerificationOtp(CurrentUser.id(), r.target());
    }

    @PostMapping("/otp/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void verifyOtp(@Valid @RequestBody OtpVerifyRequest r) {
        auth.verifyContact(CurrentUser.id(), r.target(), r.code());
    }
}
