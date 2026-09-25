package io.messager.core.infrastructure.email;

import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.ChannelStatus;
import io.messager.core.domain.ChannelType;
import jakarta.mail.Address;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class EmailInboundWorker {
    private static final Logger log=LoggerFactory.getLogger(EmailInboundWorker.class);
    private final ChannelIdentityRepository channels;
    private io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setHeartbeats(io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats) { this.heartbeats = heartbeats; }
    private final EmailAdapter adapter;
    private final ReceiveInboundMessageUseCase inbound;
    private final JdbcTemplate jdbc;
    public EmailInboundWorker(ChannelIdentityRepository channels,EmailAdapter adapter,ReceiveInboundMessageUseCase inbound,JdbcTemplate jdbc) {
        this.channels=channels; this.adapter=adapter; this.inbound=inbound; this.jdbc=jdbc;
    }
    @Scheduled(fixedDelayString="${messaging.email.poll-interval-ms:10000}")
    public void poll() {
        if (heartbeats != null) heartbeats.beat("email");
        for(var channel:channels.findByChannelType(ChannelType.EMAIL)) {
            if(channel.status()!=ChannelStatus.CONNECTED) continue;
            try (Store store=adapter.imap(adapter.config(channel.id()))) {
                Folder folder=store.getFolder("INBOX"); folder.open(Folder.READ_ONLY);
                try {
                    UIDFolder uids=(UIDFolder)folder;
                    long validity=uids.getUIDValidity();
                    long last=jdbc.query("SELECT last_uid FROM messaging_core.email_poll_offsets WHERE channel_identity_id=? AND uid_validity=?",
                        (rs,row)->rs.getLong(1),channel.id().value(),validity).stream().findFirst().orElse(0L);
                    Message[] messages=uids.getMessagesByUID(last+1,UIDFolder.LASTUID);
                    int count=0;
                    for(Message mail:messages) {
                        if(++count>100) break;
                        long uid=uids.getUID(mail);
                        if(uid<=last) continue;
                        Address[] senders=mail.getFrom();
                        String sender=senders!=null && senders.length>0 && senders[0] instanceof InternetAddress address ? address.getAddress() : null;
                        String text=mail.getSize()>64000 ? null : plainText(mail,0);
                        if(sender!=null && text!=null && !text.isBlank() && text.length()<=16000 &&
                           !sender.equalsIgnoreCase(channel.externalRef()))
                            // RFC5322 From is not authenticated identity. Persist for audit, but never
                            // trigger automation from a spoofable email header.
                            inbound.receive(channel.id(),validity+":"+uid,sender,text,false);
                        jdbc.update("INSERT INTO messaging_core.email_poll_offsets(channel_identity_id,uid_validity,last_uid) VALUES (?,?,?) " +
                            "ON CONFLICT (channel_identity_id) DO UPDATE SET uid_validity=EXCLUDED.uid_validity,last_uid=EXCLUDED.last_uid,updated_at=now()",
                            channel.id().value(),validity,uid);
                        last=uid;
                    }
                } finally { folder.close(false); }
            } catch(Exception exception) {
                log.warn("Email polling failed for channel {}: {}",channel.id().value(),exception.getClass().getSimpleName());
            }
        }
    }
    private static String plainText(Part part,int depth) throws Exception {
        if(depth>4 || Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) return null;
        if(part.isMimeType("text/plain")) {
            Object content=part.getContent(); return content instanceof String value ? value : null;
        }
        if(part.isMimeType("multipart/*")) {
            Object content=part.getContent();
            if(content instanceof Multipart multipart)
                for(int i=0;i<Math.min(10,multipart.getCount());i++) {
                    String value=plainText(multipart.getBodyPart(i),depth+1);
                    if(value!=null) return value;
                }
        }
        return null;
    }
}
