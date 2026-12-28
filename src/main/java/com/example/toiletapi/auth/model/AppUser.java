package com.example.toiletapi.auth.model;

import com.example.toiletapi.global.time.KoreanTime;
import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.*;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "app_user")
public class AppUser {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_id") private Long id;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20) private UserStatus status = UserStatus.PENDING_CONSENT;
    @Column(name = "display_name", length = 100) private String displayName;
    @Column(name = "ranking_enabled", nullable = false) private boolean rankingEnabled = true;
    @Column(length = 255) private String email;
    @Column(name = "email_ciphertext", length = 2048) private String emailCiphertext;
    @Column(name = "email_lookup_hash", length = 64) private String emailLookupHash;
    @Column(name = "email_masked", length = 320) private String emailMasked;
    @Column(name = "email_verified", nullable = false) private boolean emailVerified;
    @Column(name = "last_login_at") private LocalDateTime lastLoginAt;
    @Column(name = "auth_version", nullable = false) private long authVersion;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;
    @PrePersist void onCreate() { var now = KoreanTime.now(); createdAt = now; updatedAt = now; }
    @PreUpdate void onUpdate() { updatedAt = KoreanTime.now(); }

    public static AppUser create(String displayName, String email, boolean emailVerified) {
        AppUser user = new AppUser();
        user.displayName = displayName;
        user.email = email;
        user.emailVerified = emailVerified;
        return user;
    }

    /** Email remains provider-owned; the display name becomes user-owned after initial signup. */
    public void refreshOAuthProfile(String displayName, String email, boolean emailVerified) {
        if ((this.displayName == null || this.displayName.isBlank()) && displayName != null && !displayName.isBlank()) {
            this.displayName = displayName;
        }
        if (email != null && !email.isBlank()) {
            this.email = email;
            this.emailVerified = emailVerified;
        }
        this.lastLoginAt = KoreanTime.now();
    }

    public void activateAfterConsent() {
        if (status == UserStatus.PENDING_CONSENT) status = UserStatus.ACTIVE;
    }

    public void changeDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public void changeRankingPreference(boolean enabled) {
        this.rankingEnabled = enabled;
    }

    public String getMaskedEmail() {
        return email != null ? com.example.toiletapi.auth.privacy.EmailMask.mask(email) : emailMasked;
    }

    public void protectEmail(String ciphertext, String lookupHash, String masked) {
        this.emailCiphertext = ciphertext;
        this.emailLookupHash = lookupHash;
        this.emailMasked = masked;
        this.email = null;
    }

    public void withdraw() {
        status = UserStatus.WITHDRAWN;
        displayName = "탈퇴한 사용자";
        email = null;
        emailCiphertext = null;
        emailLookupHash = null;
        emailMasked = null;
        emailVerified = false;
        lastLoginAt = null;
        authVersion++;
    }

    public void restore(String nickname) {
        status = UserStatus.PENDING_CONSENT;
        displayName = nickname == null || nickname.isBlank() ? "급똥 사용자" : nickname;
        authVersion++;
    }
}
