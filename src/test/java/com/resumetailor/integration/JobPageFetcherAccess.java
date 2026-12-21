package com.resumetailor.integration;

import java.net.InetAddress;

/** Test access to the package-private address check. */
public final class JobPageFetcherAccess {

    private JobPageFetcherAccess() {
    }

    public static boolean isPublic(InetAddress address) {
        return JobPageFetcher.isPublic(address);
    }
}
