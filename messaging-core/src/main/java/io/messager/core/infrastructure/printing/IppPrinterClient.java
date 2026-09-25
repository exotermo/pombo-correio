package io.messager.core.infrastructure.printing;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Minimal IPP/2.0 client for PDF-capable IPP Everywhere printers. No raw TCP/9100. */
@Component
public class IppPrinterClient {
    private final List<String> allowedHosts;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    public IppPrinterClient(@Value("${messaging.printers.allowed-hosts:}") String allowedHosts) {
        this.allowedHosts=Arrays.stream(allowedHosts.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList();
    }
    public void validate(String ippUri) {
        byte[] response=send(ippUri,request((short)0x000B,ippUri,null));
        if(!supportsPdf(response))
            throw new IllegalArgumentException("printer does not advertise application/pdf");
    }
    public void testPrint(String ippUri) {
        byte[] pdf=pdf();
        send(ippUri,request((short)0x0002,ippUri,pdf));
    }
    private byte[] send(String ippUri,byte[] body) {
        URI uri=parse(ippUri);
        String scheme=uri.getScheme().equals("ipps") ? "https" : "http";
        // IPP and IPPS both default to port 631, unlike HTTP/HTTPS.
        URI endpoint=URI.create(scheme+"://"+uri.getRawAuthority()
            +(uri.getPort()<0 ? ":631" : "")+uri.getRawPath());
        try {
            HttpRequest request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(20))
                .header("Content-Type","application/ipp").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            HttpResponse<InputStream> response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            byte[] result;
            try(InputStream input=response.body()) { result=input.readNBytes(1_048_577); }
            if(response.statusCode()!=200 || result.length<9 || result.length>1_048_576 ||
               (result[0]!=1 && result[0]!=2) ||
               ((result[2]&0xff)<<8 | result[3]&0xff)>0xff ||
               result[4]!=0 || result[5]!=0 || result[6]!=0 || result[7]!=1)
                throw new PrinterUnavailableException();
            return result;
        } catch(InterruptedException exception) {
            Thread.currentThread().interrupt(); throw new PrinterUnavailableException();
        } catch(Exception exception) { throw new PrinterUnavailableException(); }
    }
    private static boolean supportsPdf(byte[] response) {
        int offset=8;
        String currentName="";
        while(offset<response.length) {
            int tag=response[offset++]&0xff;
            if(tag==3) return false;
            if(tag<=0x0f) { currentName=""; continue; }
            if(offset+2>response.length) return false;
            int nameLength=(response[offset++]&0xff)<<8 | response[offset++]&0xff;
            if(offset+nameLength+2>response.length) return false;
            if(nameLength>0) currentName=new String(response,offset,nameLength,StandardCharsets.US_ASCII);
            offset+=nameLength;
            int valueLength=(response[offset++]&0xff)<<8 | response[offset++]&0xff;
            if(offset+valueLength>response.length) return false;
            if(tag==0x49 && "document-format-supported".equals(currentName) && valueLength==15 &&
               "application/pdf".equals(new String(response,offset,valueLength,StandardCharsets.US_ASCII)))
                return true;
            offset+=valueLength;
        }
        return false;
    }
    private URI parse(String value) {
        try {
            URI uri=URI.create(value);
            if((!"ipp".equals(uri.getScheme()) && !"ipps".equals(uri.getScheme())) || uri.getHost()==null ||
               uri.getRawUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null ||
               uri.getRawPath()==null || !uri.getRawPath().startsWith("/") || !allowedHosts.contains(uri.getHost()))
                throw new IllegalArgumentException("IPP URI host is not allowed");
            return uri;
        } catch(RuntimeException exception) { throw new IllegalArgumentException("invalid or non-allowlisted IPP URI"); }
    }
    private static byte[] request(short operation,String uri,byte[] document) {
        try {
            ByteArrayOutputStream bytes=new ByteArrayOutputStream(); DataOutputStream out=new DataOutputStream(bytes);
            out.writeByte(2); out.writeByte(0); out.writeShort(operation); out.writeInt(1); out.writeByte(1);
            attribute(out,0x47,"attributes-charset","utf-8");
            attribute(out,0x48,"attributes-natural-language","en");
            attribute(out,0x45,"printer-uri",uri);
            attribute(out,0x42,"requesting-user-name","messager");
            if(document!=null) attribute(out,0x49,"document-format","application/pdf");
            else attribute(out,0x44,"requested-attributes","document-format-supported");
            out.writeByte(3); if(document!=null) out.write(document);
            return bytes.toByteArray();
        } catch(Exception exception) { throw new IllegalStateException("IPP encoding failed"); }
    }
    private static void attribute(DataOutputStream out,int tag,String name,String value) throws Exception {
        byte[] n=name.getBytes(StandardCharsets.UTF_8),v=value.getBytes(StandardCharsets.UTF_8);
        out.writeByte(tag); out.writeShort(n.length); out.write(n); out.writeShort(v.length); out.write(v);
    }
    private static byte[] pdf() {
        try(PDDocument doc=new PDDocument(); ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            PDPage page=new PDPage(PDRectangle.A4); doc.addPage(page);
            try(PDPageContentStream stream=new PDPageContentStream(doc,page)) {
                stream.beginText(); stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),18);
                stream.newLineAtOffset(72,720); stream.showText("Messager - IPP printer test"); stream.endText();
            }
            doc.save(bytes); return bytes.toByteArray();
        } catch(Exception exception) { throw new IllegalStateException("could not render print test"); }
    }
    public static class PrinterUnavailableException extends RuntimeException { }
}
