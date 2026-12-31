package com.jobhunter.security.sessions;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.search.PageResult;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserPrincipal;
import com.jobhunter.security.AppUserRepository;

import jakarta.persistence.criteria.Predicate;

/**
 * The admin's security log (Admin -> Security): failed sign-ins, pauses, password resets, 2-step changes,
 * recovery codes used, role changes, approvals, "sign out everywhere", stolen "Keep me signed in" cookies.
 * Every part of the app records its events through record(...); the address comes from the request being handled.
 * Example (security/protection): securityEvents.record(SecurityEventType.ACCOUNT_PAUSED, userId, "5 wrong passwords").
 */
@Service
public class SecurityEvents {

    /** The admin's filters; every field may be null (= no filter). "to" includes that whole day. */
    public record Filter(SecurityEventType type, String user, LocalDate from, LocalDate to) {}

    public record EventView(Long id, Instant time, String type, Long userId, String username, String actor,
                            String address, String detail) {
        static EventView of(SecurityEvent event) {
            return new EventView(event.getId(), event.getOccurredAt(), event.getType().name(), event.getUserId(),
                    event.getUsername(), event.getActorName(), event.getAddress(), event.getDetail());
        }
    }

    private final SecurityEventRepository events;
    private final AppUserRepository users;

    public SecurityEvents(SecurityEventRepository events, AppUserRepository users) {
        this.events = events;
        this.users = users;
    }

    /**
     * Records an event about this account (null = unknown account). The signed-in user counts as the one who did it
     * when that is somebody else, e.g. the admin who reset this user's password.
     */
    @Transactional
    public void record(SecurityEventType type, Long userId, String detail) {
        record(type, userId, signedInUserId(), detail, ClientInfo.current());
    }

    @Transactional
    public void record(SecurityEventType type, Long userId, Long actorId, String detail, ClientInfo client) {
        SecurityEvent event = new SecurityEvent(type, Instant.now());
        event.setUserId(userId);
        event.setUsername(usernameOf(userId));
        if (actorId != null && !actorId.equals(userId)) {
            event.setActorId(actorId);
            event.setActorName(usernameOf(actorId));
        }
        event.setAddress((client == null ? ClientInfo.NONE : client).address());
        event.setDetail(cut(detail));
        events.save(event);
    }

    /** One page of the log, the newest first. */
    public PageResult<EventView> search(Filter filter, int page, int size) {
        Sort newestFirst = Sort.by(Sort.Direction.DESC, "occurredAt", "id");
        return PageResult.of(events.findAll(matching(filter), PageResult.request(page, size, newestFirst))).map(EventView::of);
    }

    /** The filters as a standard JPA criteria query (the same on H2 and PostgreSQL). */
    private static Specification<SecurityEvent> matching(Filter filter) {
        return (root, query, builder) -> {
            List<Predicate> rules = new ArrayList<>();
            if (filter.type() != null) rules.add(builder.equal(root.get("type"), filter.type()));
            if (filter.user() != null && !filter.user().isBlank()) {
                String text = "%" + filter.user().trim().toLowerCase(Locale.ROOT) + "%";
                rules.add(builder.like(builder.lower(root.<String>get("username")), text));
            }
            if (filter.from() != null) {
                rules.add(builder.greaterThanOrEqualTo(root.<Instant>get("occurredAt"), startOf(filter.from())));
            }
            if (filter.to() != null) {
                rules.add(builder.lessThan(root.<Instant>get("occurredAt"), startOf(filter.to().plusDays(1))));
            }
            return builder.and(rules.toArray(new Predicate[0]));
        };
    }

    private static Instant startOf(LocalDate day) {
        return day.atStartOfDay(ZoneId.systemDefault()).toInstant();
    }

    private String usernameOf(Long userId) {
        if (userId == null) return null;
        return users.findById(userId).map(AppUser::getUsername).orElse(null);
    }

    private static Long signedInUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AppUserPrincipal principal) {
            return principal.appUserId();
        }
        return null;
    }

    private static String cut(String detail) {
        if (detail == null) return null;
        return detail.length() <= SecurityEvent.MAX_DETAIL_LENGTH ? detail : detail.substring(0, SecurityEvent.MAX_DETAIL_LENGTH);
    }
}
