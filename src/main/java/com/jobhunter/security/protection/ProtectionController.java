package com.jobhunter.security.protection;

import java.time.Instant;
import java.util.Optional;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The two public helpers of the sign-in, sign-up and invite pages (SecurityConfig lets everybody call them):
 * - GET /api/auth/puzzle: a new bot puzzle for the page to solve in the background (PuzzleService);
 * - POST /api/auth/invite-check: does this invite link still work? (POST, so the secret is in the body, never in an
 *   address that a log could keep.)
 */
@RestController
public class ProtectionController {

    public record InviteCheckRequest(String invite) {
        @Override
        public String toString() {
            return "InviteCheckRequest[invite=(hidden)]";
        }
    }

    /** expiresAt: when the link stops working; null when it does not work. */
    public record InviteCheck(boolean valid, Instant expiresAt) {}

    private final PuzzleService puzzles;
    private final SignUpService signUps;

    public ProtectionController(PuzzleService puzzles, SignUpService signUps) {
        this.puzzles = puzzles;
        this.signUps = signUps;
    }

    @GetMapping("/api/auth/puzzle")
    public PuzzleService.Puzzle puzzle() {
        return puzzles.newPuzzle(Instant.now());
    }

    @PostMapping("/api/auth/invite-check")
    public InviteCheck checkInvite(@RequestBody InviteCheckRequest request) {
        Optional<Instant> expiresAt = signUps.inviteExpiry(request.invite(), Instant.now());
        return new InviteCheck(expiresAt.isPresent(), expiresAt.orElse(null));
    }
}
