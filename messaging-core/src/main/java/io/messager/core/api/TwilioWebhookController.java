package io.messager.core.api;

import com.twilio.security.RequestValidator;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import io.messager.core.infrastructure.sms.TwilioSmsAdapter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/webhooks/twilio")
public class TwilioWebhookController {
    private final TwilioSmsAdapter sms;
    private final ChannelIdentityRepository channels;
    private final ReceiveInboundMessageUseCase inbound;
    public TwilioWebhookController(TwilioSmsAdapter sms,ChannelIdentityRepository channels,ReceiveInboundMessageUseCase inbound) {
        this.sms=sms; this.channels=channels; this.inbound=inbound;
    }
    @PostMapping(value="/{channelId}",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE,produces=MediaType.APPLICATION_XML_VALUE)
    @Operation(summary="Receive Twilio SMS",description="Twilio-signed form webhook. Configure the channel-specific HTTPS URL shown after registration; unsigned requests are rejected.")
    @ApiResponse(responseCode="200",description="Message accepted or idempotently deduplicated; empty TwiML response")
    @ApiResponse(responseCode="400",description="Invalid SMS fields")
    @ApiResponse(responseCode="403",description="Invalid Twilio signature or wrong account/number")
    @ApiResponse(responseCode="404",description="Unknown or non-SMS channel")
    public String receive(@PathVariable UUID channelId,@RequestHeader(value="X-Twilio-Signature",required=false) String signature,
                          @RequestParam MultiValueMap<String,String> form) {
        ChannelIdentityId id=new ChannelIdentityId(channelId);
        var channel=channels.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if(channel.channelType()!=ChannelType.SMS) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var config=sms.config(id);
        Map<String,String> params=new HashMap<>();
        form.forEach((key,values) -> {
            if(values.size()!=1) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            params.put(key,values.getFirst());
        });
        if(signature==null || !new RequestValidator(config.authToken()).validate(sms.webhookUrl(id),params,signature))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if(!config.accountSid().equals(params.get("AccountSid")) || !config.fromNumber().equals(params.get("To")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String messageId=params.get("MessageSid"), from=params.get("From"), text=params.get("Body");
        if(messageId==null || !messageId.matches("SM[0-9a-fA-F]{32}") || from==null || !from.matches("\\+[1-9][0-9]{6,14}") ||
           text==null || text.isBlank() || text.length()>16000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        inbound.receive(id,messageId,from,text);
        return "<Response/>";
    }
}
