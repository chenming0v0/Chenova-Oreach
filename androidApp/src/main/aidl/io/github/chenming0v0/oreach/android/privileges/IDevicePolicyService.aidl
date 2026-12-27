// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges;

import android.os.Bundle;
import android.os.IBinder;

// 事务编号 1、2 留给 Dhizuku 官方 UserService 的创建、销毁通知。
interface IDevicePolicyService {
    int getProtocolVersion() = 0;
    Bundle query(IBinder owner) = 3;
    Bundle permitOreachAccessibility(IBinder owner) = 4;
}
