package com.jobhunter.security.protection;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.CurrentUser;

/**
 * Admin → Users → Invites: create a one-time invite link (shown once, to copy and send), list the invites, and take
 * an open one back. Only admins get here (/api/admin/**, SecurityConfig). The rules live in InviteService.
 */
@RestController
@RequestMapping("/api/admin/invites")
public class AdminInvitesController {

    /** note: optional, for the admin's own list, e.g. "for Priya". */
    public record InviteRequest(String note) {}

    /** usedBy: the user name of the account made through it; null while unused. */
    public record InviteView(Long id, String note, String state, Instant createdAt, Instant expiresAt,
                             Instant usedAt, String usedBy) {}

    /** The answer to "create": the only time the link is shown. */
    public record CreatedInvite(InviteView invite, String link) {
        @Override
        public String toString() {   // debug logs print answers: never a usable link
            return "CreatedInvite[invite=" + invite + ", link=(hidden)]";
        }
    }

    private final InviteService invites;
    private final AppUserService users;
    private final CurrentUser currentUser;

    public AdminInvitesController(InviteService invites, AppUserService users, CurrentUser currentUser) {
        this.invites = invites;
        this.users = users;
        this.currentUser = currentUser;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedInvite create(@RequestBody(required = false) InviteRequest request) {
        String note = request == null ? null : request.note();
        InviteService.NewInvite created = invites.create(currentUser.id(), note, Instant.now());
        return new CreatedInvite(view(created.invite(), Instant.now()), created.link());
    }

    @GetMapping
    public List<InviteView> list() {
        Instant now = Instant.now();
        List<InviteView> views = new ArrayList<>();
        for (Invite invite : invites.list()) views.add(view(invite, now));
        return views;
    }

    @PostMapping("/{id}/revoke")
    public InviteView revoke(@PathVariable Long id) {
        return view(invites.revoke(id, Instant.now()), Instant.now());
    }

    private InviteView view(Invite invite, Instant now) {
        String usedBy = users.findById(invite.getUsedByUserId()).map(AppUser::getUsername).orElse(null);
        return new InviteView(invite.getId(), invite.getNote(), invite.state(now).name(), invite.getCreatedAt(),
                invite.getExpiresAt(), invite.getUsedAt(), usedBy);
    }
}
