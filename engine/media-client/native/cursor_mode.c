// SPDX-License-Identifier: GPL-3.0-only
// 与固定版本 InputStream.c 同一编译单元，沿用鼠标事件的加密、可靠队列和关闭顺序。
#include "InputStream.c"
#include "cursor_mode.h"

int oreach_send_cursor_mode(int local) {
    if (!atomic_load_explicit(&initialized, memory_order_acquire)) return -2;
    PPACKET_HOLDER holder = allocatePacketHolder(0);
    if (!holder) return -1;
    holder->channelId = CTRL_CHANNEL_MOUSE;
    holder->enetPacketFlags = ENET_PACKET_FLAG_RELIABLE;
    holder->packet.header.size = BE32(sizeof(holder->packet.header.magic));
    holder->packet.header.magic = LE32(local ? OREACH_CURSOR_LOCAL_MAGIC : OREACH_CURSOR_HOST_MAGIC);

    // 模式之后的移动须排在模式消息之后。
    PltLockMutex(&batchedInputMutex);
    currentQueuedAbsoluteMousePacket = NULL;
    currentQueuedRelativeMousePacket = NULL;
    PltUnlockMutex(&batchedInputMutex);
    int result = LbqOfferQueueItem(&packetQueue, holder, &holder->entry);
    if (result != LBQ_SUCCESS) freePacketHolder(holder);
    return result;
}
