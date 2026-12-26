package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Sees to it that a session whose user had to log in again goes on for that user only.
 * When somebody logs in to such a session, the user is compared with the one whose login
 * was taken out: for the same user the session goes on as it was; for another user
 * everything the session held for the first is removed, so that the second starts with an
 * empty session and finds nothing of the first in it.
 *
 * <p>
 * It listens to the event Spring Security publishes after a login with a browser, on the
 * thread of the request, which is how it finds the session; it works the same for the
 * sessions of the servlet container and for those of Spring Session.
 */
public class SsfRequiredAuthenticationListener implements ApplicationListener<InteractiveAuthenticationSuccessEvent> {

    private static final Log logger = LogFactory.getLog(SsfRequiredAuthenticationListener.class);

    @Override
    public void onApplicationEvent(InteractiveAuthenticationSuccessEvent event) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servlet)) {
            return;
        }
        HttpServletRequest request = servlet.getRequest();
        HttpSession session = request.getSession(false);
        if (session == null
                || !(session.getAttribute(SsfRequiredAuthentication.ATTRIBUTE) instanceof List<?> remembered)) {
            return;
        }
        session.removeAttribute(SsfRequiredAuthentication.ATTRIBUTE);
        if (isSameUser(event, remembered)) {
            return;
        }
        // another user than the one who had to log in again: nothing of the first is
        // left to the second
        List<String> names = SsfRequiredAuthentication.attributeNames(remembered);
        names.forEach(session::removeAttribute);
        logger.warn("Another user logged in to a session whose user had to log in again: removed the " + names.size()
                + " attribute(s) the session held for the user before");
    }

    protected boolean isSameUser(InteractiveAuthenticationSuccessEvent event, List<?> remembered) {
        return SsfRequiredAuthentication.isSameUser(remembered, event.getAuthentication());
    }

}
