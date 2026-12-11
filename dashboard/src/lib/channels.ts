// When the dashboard offers "Reparear (mesmo canal)". The core decides for real (POST /channels/{id}/repair answers 409/400
// otherwise); this only hides a button that would fail.
export interface RepairableChannel { channelType: string; status: string }

export function canRepair(channel: RepairableChannel | null | undefined, canManage: boolean): boolean {
  return !!channel && canManage && channel.channelType === "WHATSAPP" && ["CONNECTED", "DISCONNECTED"].includes(channel.status);
}

export const REPAIR_CONFIRMATION =
  "Reparear este canal?\n\nDesconecta o aparelho atual, guarda a sessão antiga e mostra um QR novo. " +
  "Escaneie com o MESMO número de WhatsApp. O canal, o histórico e os vínculos com as integrações são mantidos.";
