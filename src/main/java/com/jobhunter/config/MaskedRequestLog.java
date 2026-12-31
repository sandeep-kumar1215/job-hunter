package com.jobhunter.config;

import java.io.CharArrayWriter;
import java.util.ArrayList;
import java.util.List;

import org.apache.catalina.Valve;
import org.apache.catalina.valves.AccessLogValve;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import com.jobhunter.util.SecretMask;

/**
 * Hides secrets in the request log (server.tomcat.accesslog in local.yml), which Tomcat writes with the full request
 * line: "GET /login/oauth2/code/google?state=...&code=4/0Ab..." keeps its path, but the value of code, token, key,
 * password and the like becomes *** (SecretMask), also in a Referer that is logged. Spring Boot sets up Tomcat's
 * AccessLogValve from the settings; this class swaps it for the same valve that masks each line, every setting copied.
 */
@Component
public class MaskedRequestLog implements WebServerFactoryCustomizer<TomcatServletWebServerFactory>, Ordered {

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;   // after Spring Boot's own customizer, which adds the access log valve
    }

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        List<Valve> valves = new ArrayList<>();
        for (Valve valve : factory.getEngineValves()) {
            valves.add(valve.getClass() == AccessLogValve.class ? MaskingValve.copyOf((AccessLogValve) valve) : valve);
        }
        factory.setEngineValves(valves);
    }

    /** Tomcat's access log valve, with every line masked before it is written. */
    static class MaskingValve extends AccessLogValve {

        @Override
        public void log(CharArrayWriter message) {
            super.log(masked(message));
        }

        /** The line with its secrets hidden; the same writer when there is nothing to hide. */
        static CharArrayWriter masked(CharArrayWriter message) {
            String line = message.toString();
            String safe = SecretMask.mask(line);
            if (safe.equals(line)) return message;
            CharArrayWriter out = new CharArrayWriter(safe.length() + 2);
            out.append(safe);
            return out;
        }

        /** A masking valve with the settings Spring Boot gave the original one (TomcatWebServerFactoryCustomizer). */
        static MaskingValve copyOf(AccessLogValve original) {
            MaskingValve copy = new MaskingValve();
            copy.setEnabled(original.getEnabled());
            copy.setPattern(original.getPattern());
            copy.setDirectory(original.getDirectory());
            copy.setPrefix(original.getPrefix());
            copy.setSuffix(original.getSuffix());
            copy.setEncoding(original.getEncoding());
            copy.setLocale(original.getLocale());
            copy.setFileDateFormat(original.getFileDateFormat());
            copy.setRotatable(original.isRotatable());
            copy.setRenameOnRotate(original.isRenameOnRotate());
            copy.setMaxDays(original.getMaxDays());
            copy.setCheckExists(original.isCheckExists());
            copy.setBuffered(original.isBuffered());
            copy.setConditionIf(original.getConditionIf());
            copy.setConditionUnless(original.getConditionUnless());
            copy.setIpv6Canonical(original.getIpv6Canonical());
            copy.setRequestAttributesEnabled(original.getRequestAttributesEnabled());
            copy.setMaxLogMessageBufferSize(original.getMaxLogMessageBufferSize());
            return copy;
        }
    }
}
