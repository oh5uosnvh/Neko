package io.nekohasekai.sagernet.aidl;

import io.nekohasekai.sagernet.aidl.ISubscriptionUpdatesCallback;

oneway interface ISubscriptionUpdates {
    void subscribe(ISubscriptionUpdatesCallback callback);
    void unsubscribe(ISubscriptionUpdatesCallback callback);
}
