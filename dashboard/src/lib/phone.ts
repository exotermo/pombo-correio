// Warning (never a correction: there are numbers from other countries) for a phone typed without the country code.
// WhatsApp and SMS in Brazil need the 55 in front; a bare DDD+number (10–11 digits) is the usual slip.
export type PhoneChannel = "WHATSAPP" | "SMS";

export function phoneWarning(value: string, channel: PhoneChannel): string | null {
  const raw = (value ?? "").trim();
  if (!raw || raw.includes("@")) return null;
  const digits = raw.replace(/\D/g, "");
  if (digits.length === 0) return null;
  if ((digits.length === 10 || digits.length === 11) && !digits.startsWith("55")) {
    const sugestao = channel === "SMS" ? `+55${digits}` : `55${digits}`;
    return `Parece faltar o 55 do Brasil. Se for número brasileiro, use ${sugestao}.`;
  }
  if (channel === "SMS" && !raw.startsWith("+")) return "SMS usa o formato E.164, com + na frente (ex.: +5541999999999).";
  return null;
}
