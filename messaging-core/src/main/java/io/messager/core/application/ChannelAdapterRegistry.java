package io.messager.core.application;

import io.messager.core.domain.ChannelType;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public class ChannelAdapterRegistry {
    private final Map<ChannelType, ChannelAdapter> adapters;

    public ChannelAdapterRegistry(List<ChannelAdapter> adapters) {
        this.adapters = adapters.stream().collect(Collectors.toMap(ChannelAdapter::channelType, Function.identity()));
    }

    public java.util.Set<ChannelType> types() { return java.util.Set.copyOf(adapters.keySet()); }

    public ChannelAdapter get(ChannelType type) {
        ChannelAdapter adapter = adapters.get(type);
        if (adapter == null) throw new UnsupportedChannelTypeException(type);
        return adapter;
    }

    public static class UnsupportedChannelTypeException extends RuntimeException {
        public UnsupportedChannelTypeException(ChannelType type) { super("no adapter registered for channel type: " + type); }
    }
}
