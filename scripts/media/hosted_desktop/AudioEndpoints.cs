// SPDX-License-Identifier: AGPL-3.0-only
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

namespace Oreach.HostedDesktop
{
    public enum AudioFlow { Render = 0, Capture = 1 }
    public enum AudioRole { Console = 0, Multimedia = 1, Communications = 2 }

    [StructLayout(LayoutKind.Sequential)]
    public struct PropertyKey
    {
        public Guid FormatId;
        public uint PropertyId;
        public PropertyKey(Guid formatId, uint propertyId) { FormatId = formatId; PropertyId = propertyId; }
    }

    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IMMDeviceEnumerator
    {
        [PreserveSig] int EnumAudioEndpoints(AudioFlow flow, uint stateMask, out IMMDeviceCollection devices);
        [PreserveSig] int GetDefaultAudioEndpoint(AudioFlow flow, AudioRole role, out IMMDevice device);
        [PreserveSig] int GetDevice([MarshalAs(UnmanagedType.LPWStr)] string id, out IMMDevice device);
    }

    [ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-C0A7BDAEBB6C"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IMMDeviceCollection
    {
        [PreserveSig] int GetCount(out uint count);
        [PreserveSig] int Item(uint index, out IMMDevice device);
    }

    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IMMDevice
    {
        [PreserveSig] int Activate(ref Guid iid, uint classContext, IntPtr activationParams, out IntPtr instance);
        [PreserveSig] int OpenPropertyStore(uint access, out IPropertyStore properties);
        [PreserveSig] int GetId(out IntPtr id);
        [PreserveSig] int GetState(out uint state);
    }

    [ComImport, Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IPropertyStore
    {
        [PreserveSig] int GetCount(out uint count);
        [PreserveSig] int GetAt(uint index, out PropertyKey key);
        [PreserveSig] int GetValue(ref PropertyKey key, IntPtr value);
        [PreserveSig] int SetValue(ref PropertyKey key, IntPtr value);
        [PreserveSig] int Commit();
    }

    [ComImport, Guid("F8679F50-850A-41CF-9C72-430F290290C8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IPolicyConfig
    {
        [PreserveSig] int GetMixFormat([MarshalAs(UnmanagedType.LPWStr)] string id, out IntPtr format);
        [PreserveSig] int GetDeviceFormat([MarshalAs(UnmanagedType.LPWStr)] string id, [MarshalAs(UnmanagedType.Bool)] bool defaultFormat, out IntPtr format);
        [PreserveSig] int ResetDeviceFormat([MarshalAs(UnmanagedType.LPWStr)] string id);
        [PreserveSig] int SetDeviceFormat([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr format, IntPtr mixFormat);
        [PreserveSig] int GetProcessingPeriod([MarshalAs(UnmanagedType.LPWStr)] string id, [MarshalAs(UnmanagedType.Bool)] bool defaultPeriod, out long defaultValue, out long minimumValue);
        [PreserveSig] int SetProcessingPeriod([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr period);
        [PreserveSig] int GetShareMode([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr mode);
        [PreserveSig] int SetShareMode([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr mode);
        [PreserveSig] int GetPropertyValue([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr key, IntPtr value);
        [PreserveSig] int SetPropertyValue([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr key, IntPtr value);
        [PreserveSig] int SetDefaultEndpoint([MarshalAs(UnmanagedType.LPWStr)] string id, AudioRole role);
        [PreserveSig] int SetEndpointVisibility([MarshalAs(UnmanagedType.LPWStr)] string id, [MarshalAs(UnmanagedType.Bool)] bool visible);
    }

    [ComImport, Guid("870AF99C-171D-4F9E-AF0D-E63DF40C2BC9")]
    public class PolicyConfigClient { }

    public sealed class AudioEndpointRecord
    {
        public string Flow { get; set; }
        public string FriendlyName { get; set; }
        public string Id { get; set; }
        public string State { get; set; }
        public string Role { get; set; }
        public bool IsDefault { get; set; }
    }

    public static class AudioEndpoints
    {
        private const uint DeviceStateActive = 1;
        private const uint StgmRead = 0;
        private const uint ClsctxAll = 23;
        private static readonly Guid DeviceNameKey = new Guid("A45C254E-DF1C-4EFD-8020-67D146A850E0");

        [DllImport("propsys.dll", PreserveSig = true)]
        private static extern int PropVariantToStringAlloc(IntPtr value, out IntPtr text);
        [DllImport("ole32.dll")]
        private static extern void PropVariantClear(IntPtr value);
        [DllImport("ole32.dll")]
        private static extern void CoTaskMemFree(IntPtr value);

        private static string FriendlyName(IMMDevice device)
        {
            IPropertyStore store;
            Marshal.ThrowExceptionForHR(device.OpenPropertyStore(StgmRead, out store));
            var value = Marshal.AllocCoTaskMem(24);
            try
            {
                for (int index = 0; index < 24; index++) Marshal.WriteByte(value, index, 0);
                var key = new PropertyKey(DeviceNameKey, 14);
                Marshal.ThrowExceptionForHR(store.GetValue(ref key, value));
                IntPtr text;
                Marshal.ThrowExceptionForHR(PropVariantToStringAlloc(value, out text));
                try { return Marshal.PtrToStringUni(text); }
                finally { CoTaskMemFree(text); }
            }
            finally
            {
                PropVariantClear(value);
                Marshal.FreeCoTaskMem(value);
                Marshal.ReleaseComObject(store);
            }
        }

        private static string DeviceId(IMMDevice device)
        {
            IntPtr value;
            Marshal.ThrowExceptionForHR(device.GetId(out value));
            try { return Marshal.PtrToStringUni(value); }
            finally { CoTaskMemFree(value); }
        }

        public static AudioEndpointRecord[] PrepareAndDescribe()
        {
            var type = Type.GetTypeFromCLSID(new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E"));
            var enumerator = (IMMDeviceEnumerator)Activator.CreateInstance(type);
            var endpoints = new List<AudioEndpointRecord>();
            try
            {
                IMMDeviceCollection collection;
                Marshal.ThrowExceptionForHR(enumerator.EnumAudioEndpoints(AudioFlow.Render, DeviceStateActive, out collection));
                uint count;
                Marshal.ThrowExceptionForHR(collection.GetCount(out count));
                string cableId = null;
                for (uint i = 0; i < count; i++)
                {
                    IMMDevice device;
                    Marshal.ThrowExceptionForHR(collection.Item(i, out device));
                    try
                    {
                        var name = FriendlyName(device);
                        var id = DeviceId(device);
                        uint state;
                        Marshal.ThrowExceptionForHR(device.GetState(out state));
                        endpoints.Add(new AudioEndpointRecord { Flow = "Render", FriendlyName = name, Id = id, State = state.ToString(), Role = null, IsDefault = false });
                        if (name.IndexOf("CABLE Input", StringComparison.OrdinalIgnoreCase) >= 0 &&
                            name.IndexOf("VB-Audio", StringComparison.OrdinalIgnoreCase) >= 0)
                        {
                            if (cableId != null) throw new InvalidOperationException("多个活跃 VB-CABLE Render endpoint");
                            cableId = id;
                        }
                    }
                    finally { Marshal.ReleaseComObject(device); }
                }
                Marshal.ReleaseComObject(collection);
                if (cableId == null) throw new InvalidOperationException("没有找到固定驱动对应的活跃 VB-CABLE Render endpoint");
                var policy = (IPolicyConfig)new PolicyConfigClient();
                try
                {
                    foreach (AudioRole role in Enum.GetValues(typeof(AudioRole)))
                        Marshal.ThrowExceptionForHR(policy.SetDefaultEndpoint(cableId, role));
                }
                finally { Marshal.ReleaseComObject(policy); }
                foreach (AudioRole role in Enum.GetValues(typeof(AudioRole)))
                {
                    IMMDevice current;
                    Marshal.ThrowExceptionForHR(enumerator.GetDefaultAudioEndpoint(AudioFlow.Render, role, out current));
                    try
                    {
                        var currentId = DeviceId(current);
                        var currentName = FriendlyName(current);
                        if (currentId != cableId) throw new InvalidOperationException("Windows 默认 Render endpoint 未切换到已验签 VB-CABLE");
                        endpoints.Add(new AudioEndpointRecord { Flow = "Render", FriendlyName = currentName, Id = currentId, State = "Active", Role = role.ToString(), IsDefault = true });
                    }
                    finally { Marshal.ReleaseComObject(current); }
                }
                return endpoints.ToArray();
            }
            finally { Marshal.ReleaseComObject(enumerator); }
        }
    }
}
