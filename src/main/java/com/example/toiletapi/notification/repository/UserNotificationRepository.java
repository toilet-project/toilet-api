package com.example.toiletapi.notification.repository;

import com.example.toiletapi.notification.model.NotificationType;
import com.example.toiletapi.notification.model.UserNotification;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserNotificationRepository extends JpaRepository<UserNotification, Long> {
    // Decision messages snapshot the facility name. Check live visibility before pagination
    // and before marking a message read, which also returns its content to the caller.
    String MY_VISIBLE_NOTIFICATIONS = """
            where n.userId = :userId
              and not exists (
                select r.id from ToiletReport r, Toilet t
                where n.referenceType = 'TOILET_REPORT' and r.id = n.referenceId
                  and t.id = r.toiletId and t.visibilityStatus = 'HIDDEN_PRIVATE'
              )
            """;

    @Query("select n from UserNotification n " + MY_VISIBLE_NOTIFICATIONS
            + "and (:unreadOnly = false or n.readAt is null)")
    Page<UserNotification> findMine(@Param("userId") Long userId, @Param("unreadOnly") boolean unreadOnly, Pageable pageable);

    @Query("select count(n) from UserNotification n " + MY_VISIBLE_NOTIFICATIONS + "and n.readAt is null")
    long countByUserIdAndReadAtIsNull(@Param("userId") Long userId);

    @Query("select n from UserNotification n " + MY_VISIBLE_NOTIFICATIONS + "and n.id = :id")
    Optional<UserNotification> findByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

    boolean existsByUserIdAndTypeAndReferenceTypeAndReferenceId(Long userId, NotificationType type, String referenceType, Long referenceId);

    @Modifying(clearAutomatically = true)
    @Query("update UserNotification n set n.readAt = :readAt " + MY_VISIBLE_NOTIFICATIONS + "and n.readAt is null")
    int markAllRead(@Param("userId") Long userId, @Param("readAt") LocalDateTime readAt);
}
