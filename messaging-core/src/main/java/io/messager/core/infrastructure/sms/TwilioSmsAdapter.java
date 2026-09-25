package io.messager.core.infrastructure.sms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.application.ChannelAdapter;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TwilioSmsAdapter implements ChannelAdapter {
    private final ChannelCredentialRepository credentials;
    private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String apiBase;
    private final String publicBase;
    public TwilioSmsAdapter(ChannelCredentialRepository credentials,ObjectMapper json,
                            @Value("${messaging.sms.api-base-url:https://api.twilio.com}") String apiBase,
                            @Value("${messaging.sms.public-base-url:}") String publicBase) {
        this.credentials=credentials; this.json=json; this.apiBase=apiBase.replaceAll("/+$","");
        this.publicBase=publicBase.replaceAll("/+$","");
    }
    @Override public ChannelType channelType() { return ChannelType.SMS; }
    @Override public PairingInfo startPairing(ChannelIdentityId id) {
        if (!publicBase.startsWith("https://")) throw new IllegalArgumentException("messaging.sms.public-base-url must be HTTPS");
        Config config=config(id);
        String accountPath=apiBase+"/2010-04-01/Accounts/"+config.accountSid();
        HttpRequest request=HttpRequest.newBuilder(URI.create(accountPath+".json"))
            .timeout(Duration.ofSeconds(10)).header("Authorization",basic(config)).GET().build();
        try {
            HttpResponse<String> response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) throw new SmsUnavailableException();
            HttpRequest numberRequest=HttpRequest.newBuilder(URI.create(accountPath+
                "/IncomingPhoneNumbers.json?PhoneNumber="+encode(config.fromNumber())+"&PageSize=1"))
                .timeout(Duration.ofSeconds(10)).header("Authorization",basic(config)).GET().build();
            HttpResponse<String> numbers=http.send(numberRequest,HttpResponse.BodyHandlers.ofString());
            if(numbers.statusCode()!=200) throw new SmsUnavailableException();
            JsonNode entries=json.readTree(numbers.body()).path("incoming_phone_numbers");
            if(!entries.isArray() || !entries.elements().hasNext() ||
               !config.fromNumber().equals(entries.get(0).path("phone_number").asText()) ||
               !config.accountSid().equals(entries.get(0).path("account_sid").asText()))
                throw new SenderNotOwnedException();
            return new PairingInfo(null,null);
        } catch(SenderNotOwnedException exception) { throw exception; }
        catch(Exception exception) { throw new SmsUnavailableException(); }
    }
    @Override public String connectedExternalRef(ChannelIdentityId id) { return config(id).fromNumber(); }
    @Override public String sendMessage(ChannelIdentityId id,String to,String text) {
        if(!to.matches("\\+[1-9][0-9]{6,14}")) throw new SendFailedException("SMS recipient must be E.164");
        Config config=config(id);
        String body="From="+encode(config.fromNumber())+"&To="+encode(to)+"&Body="+encode(text);
        HttpRequest request=HttpRequest.newBuilder(URI.create(apiBase+"/2010-04-01/Accounts/"+config.accountSid()+"/Messages.json"))
            .timeout(Duration.ofSeconds(15)).header("Authorization",basic(config))
            .header("Content-Type","application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            HttpResponse<String> response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()<200 || response.statusCode()>=300) throw new SendFailedException("Twilio rejected SMS");
            JsonNode result=json.readTree(response.body());
            if(!result.hasNonNull("sid")) throw new SendFailedException("Twilio omitted message SID");
            return result.path("sid").asText();
        } catch(Exception exception) { throw new SendFailedException("SMS send failed"); }
    }
    public Config config(ChannelIdentityId id) {
        try { return json.readValue(credentials.find(id).orElseThrow(),Config.class); }
        catch(Exception exception) { throw new SmsUnavailableException(); }
    }
    public String webhookUrl(ChannelIdentityId id) { return publicBase+"/webhooks/twilio/"+id.value(); }
    private static String basic(Config config) {
        return "Basic "+Base64.getEncoder().encodeToString((config.accountSid()+":"+config.authToken()).getBytes(StandardCharsets.UTF_8));
    }
    private static String encode(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8); }
    public record Config(String accountSid,String authToken,String fromNumber) {
        @Override public String toString() { return "Config[accountSid=REDACTED,authToken=REDACTED,fromNumber="+fromNumber+"]"; }
    }
    public static class SenderNotOwnedException extends IllegalArgumentException {
        public SenderNotOwnedException() { super("Twilio sender number does not belong to this account"); }
    }
    public static class SmsUnavailableException extends RuntimeException { }
}
