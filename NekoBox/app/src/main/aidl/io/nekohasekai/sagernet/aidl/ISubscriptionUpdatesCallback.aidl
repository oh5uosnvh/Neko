package io.nekohasekai.sagernet.aidl;

oneway interface ISubscriptionUpdatesCallback {
    void onActiveGroups(in long[] groupIds);
}
