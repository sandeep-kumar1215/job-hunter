package com.jobhunter.security.twostep;

import java.io.IOException;

import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Where a page sends somebody who is not signed in: back to the 2-step step when his sign-in is waiting for the code
 * (or for the admin's setup), so leaving that page and coming back does not ask for the password again;
 * otherwise to the sign-in page, as before.
 */
public class PendingSignInEntryPoint implements AuthenticationEntryPoint {

    private final LoginUrlAuthenticationEntryPoint loginPage = new LoginUrlAuthenticationEntryPoint("/login");

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException, jakarta.servlet.ServletException {
        if (PendingSignIn.of(request) != null) {
            response.sendRedirect(request.getContextPath() + SignInSteps.TWO_STEP_PAGE);
            return;
        }
        loginPage.commence(request, response, exception);
    }
}
