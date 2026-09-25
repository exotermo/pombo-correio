package io.messager.core.infrastructure.security;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
public class DashboardMailer {
    private final JavaMailSender sender;
    private final String from;
    private final String publicUrl;
    public DashboardMailer(ObjectProvider<JavaMailSender> sender,
                           @Value("${messaging.dashboard-auth.mail-from:}") String from,
                           @Value("${messaging.dashboard-auth.public-url:}") String publicUrl) {
        this.sender = sender.getIfAvailable(); this.from = from; this.publicUrl = publicUrl;
    }
    public boolean configured() { return sender != null && !from.isBlank() && !publicUrl.isBlank(); }
    /** Plain notification (no link/token); callers treat failures as non-fatal. */
    public void sendNotice(String to, String subject, String body) {
        if (!configured()) throw new IllegalStateException("dashboard SMTP is not configured");
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from); message.setTo(to); message.setSubject(subject); message.setText(body);
        sender.send(message);
    }
    public void sendLink(String to, String path, String token, String subject) {
        if (!configured()) throw new IllegalStateException("dashboard SMTP is not configured");
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from); message.setTo(to); message.setSubject(subject);
        message.setText("Abra o link para continuar: " + publicUrl.replaceAll("/+$", "") + path + "?token=" + token
            + "\n\nSe não solicitou isto, ignore a mensagem. O link expira e só pode ser usado uma vez.");
        sender.send(message);
    }
}
