/** User-facing Portuguese messages for the API's stable {code,message} errors; falls back to the server message. */
const MESSAGES: Record<string, string> = {
  unauthorized: "Sua sessão expirou. Entre novamente.",
  forbidden: "Você não tem permissão para realizar esta ação.",
  not_found: "Não encontramos este recurso.",
  rate_limited: "Muitas requisições em pouco tempo. Aguarde alguns segundos e tente novamente.",
  rate_limit_exceeded: "Limite de envio atingido para esta conversa. Tente novamente em instantes.",
  validation_error: "Os dados informados não são válidos. Revise os campos.",
  conflict: "Esta operação conflita com o estado atual do recurso.",
  integration_slug_conflict: "Já existe uma integração com este identificador (slug).",
  integration_revoked: "Esta integração foi revogada e não pode mais ser alterada.",
  invalid_slug: "O slug deve ter de 2 a 63 caracteres: letras minúsculas, números e hífen.",
  invalid_scope: "Uma das permissões solicitadas não é permitida para este tipo de integração.",
  invalid_callback_url: "A URL do webhook não é permitida (use http/https, sem credenciais e sem endereços de metadados).",
  invalid_contract_version: "A versão do contrato só pode ser atualizada de 1 para 2.",
  callback_paused: "Retome o webhook antes de enviar um teste.",
  cannot_modify_self: "Você não pode alterar seu próprio usuário.",
  last_owner: "O tenant precisa manter pelo menos um proprietário ativo.",
  dashboard_user_exists: "Já existe um usuário com este e-mail.",
  dashboard_auth_unavailable: "O envio de e-mails não está configurado neste ambiente.",
  internal_error: "Erro inesperado no servidor. Tente novamente; se persistir, informe o ID da requisição.",
};

export function friendlyError(cause: unknown, fallback = "Não foi possível concluir a operação."): string {
  if (typeof cause === "object" && cause !== null && "code" in cause) {
    const { code, message } = cause as { code: string | null; message?: string };
    if (code && MESSAGES[code]) return MESSAGES[code];
    if (message) return message;
  }
  return cause instanceof Error && cause.message ? cause.message : fallback;
}
