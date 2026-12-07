package com.sonam.atlas.research.network;

import io.netty.resolver.AbstractAddressResolver;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Promise;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import reactor.netty.http.HttpResources;

/** Validates the actual addresses passed to the socket, avoiding a separate DNS preflight. */
public class PublicAddressResolverGroup extends AddressResolverGroup<InetSocketAddress> {
    private final AddressResolverGroup<InetSocketAddress> delegateGroup;

    public PublicAddressResolverGroup() {
        this(null);
    }

    public PublicAddressResolverGroup(AddressResolverGroup<InetSocketAddress> delegateGroup) {
        this.delegateGroup = delegateGroup;
    }

    @Override
    protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
        @SuppressWarnings("unchecked")
        AddressResolver<InetSocketAddress> delegate = (AddressResolver<InetSocketAddress>)
                (delegateGroup == null ? HttpResources.get().getOrCreateDefaultResolver() : delegateGroup).getResolver(executor);
        return new AbstractAddressResolver<>(executor, InetSocketAddress.class) {
            @Override
            protected boolean doIsResolved(InetSocketAddress address) {
                return false;
            }

            @Override
            protected void doResolve(InetSocketAddress address, Promise<InetSocketAddress> promise) {
                var resolution = delegate.resolveAll(address);
                resolution.addListener(result -> {
                    if (!result.isSuccess()) {
                        promise.tryFailure(result.cause());
                        return;
                    }
                    List<InetSocketAddress> addresses = resolution.getNow();
                    if (addresses == null || addresses.isEmpty() || addresses.stream().anyMatch(value -> !isPublic(value.getAddress()))) {
                        promise.tryFailure(new IllegalArgumentException("Only public internet addresses may be crawled"));
                        return;
                    }
                    promise.trySuccess(addresses.getFirst());
                });
            }

            @Override
            protected void doResolveAll(InetSocketAddress address, Promise<List<InetSocketAddress>> promise) {
                var resolution = delegate.resolveAll(address);
                resolution.addListener(result -> {
                    if (!result.isSuccess()) {
                        promise.tryFailure(result.cause());
                        return;
                    }
                    List<InetSocketAddress> addresses = resolution.getNow();
                    if (addresses == null || addresses.isEmpty() || addresses.stream().anyMatch(value -> !isPublic(value.getAddress()))) {
                        promise.tryFailure(new IllegalArgumentException("Only public internet addresses may be crawled"));
                        return;
                    }
                    promise.trySuccess(addresses);
                });
            }

            @Override
            public void close() {
                // The shared resolver belongs to Reactor Netty, not this wrapper.
            }
        };
    }

    public static boolean isPublic(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = Byte.toUnsignedInt(bytes[0]);
            int second = Byte.toUnsignedInt(bytes[1]);
            int third = Byte.toUnsignedInt(bytes[2]);
            return first != 0 && first != 10 && first != 127 && first < 224
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 169 && second == 254)
                    && !(first == 172 && second >= 16 && second <= 31)
                    && !(first == 192 && (second == 168 || second == 0 || (second == 88 && third == 99)))
                    && !(first == 192 && second == 0 && third == 2)
                    && !(first == 198 && (second == 18 || second == 19 || (second == 51 && third == 100)))
                    && !(first == 203 && second == 0 && third == 113);
        }
        // Permit ordinary global-unicast IPv6 only, excluding documentation and transition ranges.
        return bytes.length == 16 && (bytes[0] & 0xe0) == 0x20
                && !(bytes[0] == 0x20 && bytes[1] == 0x01 && (Byte.toUnsignedInt(bytes[2]) < 2
                    || (bytes[2] == 0x0d && Byte.toUnsignedInt(bytes[3]) == 0xb8)))
                && !(bytes[0] == 0x20 && bytes[1] == 0x02)
                && !(bytes[0] == 0x3f && Byte.toUnsignedInt(bytes[1]) == 0xff && (bytes[2] & 0xf0) == 0);
    }
}
