package io.messager.core.application;

import io.messager.core.domain.ChannelType;
import java.util.Map;
import java.util.Set;

/** Validates the public, type-specific registration shape before any credential is stored. */
public final class ChannelRegistrationConfig {
    private ChannelRegistrationConfig() { }

    public static void validate(ChannelType type, Map<String,String> values) {
        Set<String> allowed = switch (type) {
            case WHATSAPP, TELEGRAM -> Set.of();
            case DISCORD -> Set.of("botToken", "guildId", "channelId");
            case EMAIL -> Set.of("address", "smtpHost", "smtpPort", "smtpUser", "smtpPassword",
                "smtpSecurity", "imapHost", "imapPort", "imapUser", "imapPassword", "imapSecurity");
            case SMS -> Set.of("accountSid", "authToken", "fromNumber");
        };
        if (!allowed.containsAll(values.keySet())) throw new IllegalArgumentException("unsupported channel config field");
        if (values.values().stream().anyMatch(value -> value == null || value.length() > 2048))
            throw new IllegalArgumentException("invalid channel config value");
        switch (type) {
            case WHATSAPP, TELEGRAM -> { if (!values.isEmpty()) throw new IllegalArgumentException("config is not supported"); }
            case DISCORD -> {
                required(values,"botToken",200); digits(values,"guildId"); digits(values,"channelId");
            }
            case EMAIL -> {
                if (!required(values,"address",320).matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))
                    throw new IllegalArgumentException("invalid email address");
                host(values,"smtpHost"); host(values,"imapHost");
                port(values,"smtpPort"); port(values,"imapPort");
                required(values,"smtpUser",320); required(values,"smtpPassword",2048);
                required(values,"imapUser",320); required(values,"imapPassword",2048);
                if (!Set.of("STARTTLS","SSL","NONE").contains(required(values,"smtpSecurity",10)) ||
                    !Set.of("STARTTLS","SSL","NONE").contains(required(values,"imapSecurity",10)))
                    throw new IllegalArgumentException("invalid mail transport security");
            }
            case SMS -> {
                if (!required(values,"accountSid",34).matches("AC[0-9a-fA-F]{32}")) throw new IllegalArgumentException("invalid Twilio account SID");
                if (!required(values,"authToken",64).matches("[0-9a-fA-F]{32}")) throw new IllegalArgumentException("invalid Twilio auth token");
                if (!required(values,"fromNumber",20).matches("\\+[1-9][0-9]{6,14}")) throw new IllegalArgumentException("invalid sender number");
            }
        }
    }
    private static String required(Map<String,String> values,String key,int max) {
        String value=values.get(key);
        if (value==null || value.isBlank() || value.length()>max) throw new IllegalArgumentException("invalid or missing "+key);
        return value;
    }
    private static void digits(Map<String,String> values,String key) {
        if (!required(values,key,22).matches("[0-9]{16,22}")) throw new IllegalArgumentException("invalid "+key);
    }
    private static void host(Map<String,String> values,String key) {
        if (!required(values,key,253).matches("[A-Za-z0-9.-]+")) throw new IllegalArgumentException("invalid "+key);
    }
    private static void port(Map<String,String> values,String key) {
        try { int port=Integer.parseInt(required(values,key,5)); if(port<1 || port>65535) throw new IllegalArgumentException("invalid "+key); }
        catch(NumberFormatException exception) { throw new IllegalArgumentException("invalid "+key); }
    }
}
