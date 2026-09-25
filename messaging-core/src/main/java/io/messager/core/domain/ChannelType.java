package io.messager.core.domain;

// Only WHATSAPP has an adapter today; the enum exists so Contact/Conversation/ChannelIdentity
// never hardcode "whatsapp" as a string, and a second adapter (Telegram, etc.) is a new enum
// value plus a new adapter implementation, not a schema change.
public enum ChannelType { WHATSAPP, TELEGRAM, DISCORD, EMAIL, SMS }
