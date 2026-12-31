package com.jobhunter.security.sessions;

import java.time.Instant;

/**
 * What the Devices list shows about one signed-in session, besides what Spring's SessionRegistry knows (whose
 * session it is, when it was last used): a public id for the "Sign out" button (never the session id itself, which
 * would let a script take over the session), the browser, the address, when it signed in, and the
 * "Keep me signed in" series it belongs to, if any (signing the session out ends that token too).
 */
public record DeviceInfo(String deviceId, ClientInfo client, Instant signedInAt, String rememberMeSeries) {}
