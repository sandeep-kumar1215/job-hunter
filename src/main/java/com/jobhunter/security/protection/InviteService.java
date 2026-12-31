package com.jobhunter.security.protection;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One-time invite links: the admin creates one, copies the link and sends it to a person; signing up through it
 * gives an ACTIVE account at once, in every sign-up mode but CLOSED (SignUpService).
 * The link is "/invite#" plus a random secret of 32 bytes. The part after "#" never leaves the browser on its own,
 * so it does not end up in the server's access log or in another website's Referer; the invite page sends it in
 * the body of its request. Only its SHA-256 hash is stored: a fast hash is enough for a long random secret,
 * which nobody can guess (BCrypt's slowness is for short passwords chosen by people).
 */
@Service
public class InviteService {

    public static final Duration VALID_FOR = Duration.ofDays(7);
    public static final String LINK_START = "/invite#";
    static final int MAX_NOTE_LENGTH = 200;
    private static final int SECRET_BYTES = 32;

    /** A new invite and its link. The admin sees the link only in this answer: it is not stored anywhere. */
    public record NewInvite(Invite invite, String link) {
        @Override
        public String toString() {
            return "NewInvite[id=" + invite.getId() + ", link=(hidden)]";   // debug logs never show a usable link
        }
    }

    private final InviteRepository repo;
    private final SecureRandom random = new SecureRandom();

    public InviteService(InviteRepository repo) {
        this.repo = repo;
    }

    @Transactional
    public NewInvite create(Long adminId, String note, Instant now) {
        String secret = newSecret();
        Invite invite = new Invite();
        invite.setTokenHash(hash(secret));
        invite.setNote(cleanNote(note));
        invite.setCreatedByUserId(adminId);
        invite.setCreatedAt(now);
        invite.setExpiresAt(now.plus(VALID_FOR));
        repo.save(invite);
        return new NewInvite(invite, LINK_START + secret);
    }

    /** Every invite, the newest first. */
    public List<Invite> list() {
        return repo.findAllByOrderByIdDesc();
    }

    /** The admin takes an open invite back; a used one stays as it is (its account is not touched). */
    @Transactional
    public Invite revoke(Long inviteId, Instant now) {
        Invite invite = repo.findById(inviteId).orElseThrow(() -> new NoSuchElementException("No invite with id " + inviteId));
        if (invite.getUsedAt() != null) throw new IllegalStateException("This invite was already used, so it cannot be revoked");
        if (invite.getRevokedAt() == null) invite.setRevokedAt(now);
        return invite;
    }

    /** The open invite with this secret; empty when there is none, or it was used, revoked or has expired. */
    public Optional<Invite> findOpen(String secret, Instant now) {
        if (secret == null || secret.isBlank()) return Optional.empty();
        return repo.findByTokenHash(hash(secret.trim())).filter(invite -> invite.state(now) == Invite.State.OPEN);
    }

    /**
     * Uses up the invite for this new account. Runs in the sign-up's transaction: when somebody used the link a
     * moment earlier, this throws and the new account is not saved either.
     */
    @Transactional
    public void claim(Invite invite, Long newUserId, Instant now) {
        if (repo.claim(invite.getId(), newUserId, now) != 1) {
            throw new IllegalStateException(SignUpService.INVITE_NOT_VALID);
        }
    }

    static String hash(String secret) {
        return HexFormat.of().formatHex(PuzzleService.sha256(secret));
    }

    private String newSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String cleanNote(String note) {
        String clean = note == null ? "" : note.trim();
        if (clean.length() > MAX_NOTE_LENGTH) {
            throw new IllegalArgumentException("The note must be at most " + MAX_NOTE_LENGTH + " characters");
        }
        return clean.isEmpty() ? null : clean;
    }
}
