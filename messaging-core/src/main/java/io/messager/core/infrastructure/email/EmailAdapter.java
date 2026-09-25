package io.messager.core.infrastructure.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.application.ChannelAdapter;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.Transport;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.Properties;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class EmailAdapter implements ChannelAdapter {
    private final ChannelCredentialRepository credentials;
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;
    private final boolean allowPlaintext;
    private final List<String> allowedHosts;
    public EmailAdapter(ChannelCredentialRepository credentials,ObjectMapper json,JdbcTemplate jdbc,
                        @Value("${messaging.email.allow-plaintext:false}") boolean allowPlaintext,
                        @Value("${messaging.email.allowed-hosts:}") String allowedHosts) {
        this.credentials=credentials; this.json=json; this.jdbc=jdbc; this.allowPlaintext=allowPlaintext;
        this.allowedHosts=Arrays.stream(allowedHosts.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList();
    }
    @Override public ChannelType channelType() { return ChannelType.EMAIL; }
    @Override public PairingInfo startPairing(ChannelIdentityId id) {
        Config config=config(id);
        policy(config);
        try (Store store=imap(config); Transport smtp=transport(config)) {
            Folder inbox=store.getFolder("INBOX"); inbox.open(Folder.READ_ONLY);
            try {
                UIDFolder uids=(UIDFolder)inbox;
                long next=uids.getUIDNext();
                long last=next>0 ? next-1 : inbox.getMessageCount()>0 ? uids.getUID(inbox.getMessage(inbox.getMessageCount())) : 0;
                jdbc.update("INSERT INTO messaging_core.email_poll_offsets(channel_identity_id,uid_validity,last_uid) VALUES (?,?,?)",
                    id.value(),uids.getUIDValidity(),Math.max(0,last));
            } finally { inbox.close(false); }
            return new PairingInfo(null,null);
        } catch(Exception exception) { throw new EmailUnavailableException(); }
    }
    @Override public String connectedExternalRef(ChannelIdentityId id) { return config(id).address(); }
    @Override public String sendMessage(ChannelIdentityId id,String to,String text) {
        Config config=config(id);
        try {
            InternetAddress recipient=new InternetAddress(to,true);
            recipient.validate();
            MimeMessage mail=new MimeMessage(session(config));
            mail.setFrom(new InternetAddress(config.address()));
            mail.setRecipient(Message.RecipientType.TO,recipient);
            mail.setSubject("Mensagem do Messager","UTF-8");
            mail.setText(text,"UTF-8");
            mail.saveChanges();
            try (Transport smtp=transport(config)) { smtp.sendMessage(mail,mail.getAllRecipients()); }
            return mail.getMessageID();
        } catch(Exception exception) { throw new SendFailedException("Email send failed"); }
    }
    Config config(ChannelIdentityId id) {
        try { return json.readValue(credentials.find(id).orElseThrow(),Config.class); }
        catch(Exception exception) { throw new EmailUnavailableException(); }
    }
    Store imap(Config config) throws MessagingException {
        policy(config);
        String protocol="SSL".equals(config.imapSecurity()) ? "imaps" : "imap";
        Store store=session(config).getStore(protocol);
        store.connect(config.imapHost(),Integer.parseInt(config.imapPort()),config.imapUser(),config.imapPassword());
        return store;
    }
    private Transport transport(Config config) throws MessagingException {
        policy(config);
        String protocol="SSL".equals(config.smtpSecurity()) ? "smtps" : "smtp";
        Transport transport=session(config).getTransport(protocol);
        transport.connect(config.smtpHost(),Integer.parseInt(config.smtpPort()),config.smtpUser(),config.smtpPassword());
        return transport;
    }
    private Session session(Config config) {
        Properties props=new Properties();
        for(String protocol:new String[]{"smtp","smtps","imap","imaps"}) {
            props.setProperty("mail."+protocol+".connectiontimeout","5000");
            props.setProperty("mail."+protocol+".timeout","10000");
            props.setProperty("mail."+protocol+".ssl.checkserveridentity","true");
        }
        props.setProperty("mail.smtp.starttls.enable",Boolean.toString("STARTTLS".equals(config.smtpSecurity())));
        props.setProperty("mail.smtp.starttls.required",Boolean.toString("STARTTLS".equals(config.smtpSecurity())));
        props.setProperty("mail.imap.starttls.enable",Boolean.toString("STARTTLS".equals(config.imapSecurity())));
        props.setProperty("mail.imap.starttls.required",Boolean.toString("STARTTLS".equals(config.imapSecurity())));
        props.setProperty("mail.imap.peek","true");
        return Session.getInstance(props);
    }
    private void policy(Config config) {
        if(!allowedHosts.contains(config.smtpHost()) || !allowedHosts.contains(config.imapHost()))
            throw new IllegalArgumentException("email transport host is not allowed");
        if(!allowPlaintext && ("NONE".equals(config.smtpSecurity()) || "NONE".equals(config.imapSecurity())))
            throw new IllegalArgumentException("plaintext email transport is disabled");
    }
    record Config(String address,String smtpHost,String smtpPort,String smtpUser,String smtpPassword,String smtpSecurity,
                  String imapHost,String imapPort,String imapUser,String imapPassword,String imapSecurity) {
        @Override public String toString() { return "Config[address="+address+",credentials=REDACTED]"; }
    }
    public static class EmailUnavailableException extends RuntimeException { }
}
