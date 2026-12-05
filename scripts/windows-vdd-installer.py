# SPDX-License-Identifier: AGPL-3.0-only
"""生成内置虚拟显示驱动、按整机安装的 Windows 安装器。"""
import argparse
import os
from pathlib import Path, PureWindowsPath
import shutil
import stat
import subprocess
import xml.etree.ElementTree as ET
import zipfile


APP = 'ChenovaOreachControl2'
REGISTRY_KEY = r'SOFTWARE\Chenova\Oreach\VirtualDisplay'
VDD = Path('app/resources/media/virtual-display')
ASM_V3 = 'urn:schemas-microsoft-com:asm.v3'


def installer_template(template):
    condition = 'NOT (REMOVE ~= "ALL")'
    inf = PureWindowsPath(APP, VDD, 'official-driver/MttVDD.inf')
    provision = rf'''
    <DirectoryRef Id="TARGETDIR">
      <Directory Id="System64Folder" />
    </DirectoryRef>
    <DirectoryRef Id="INSTALLDIR">
      <Component Id="OreachVirtualDisplayProvision" Guid="*" Win64="yes">
        <RegistryValue Root="HKLM" Key="{REGISTRY_KEY}" Name="InstallRoot"
            Type="string" Value="[INSTALLDIR]" KeyPath="yes" />
      </Component>
    </DirectoryRef>
    <SetProperty Id="OreachMachineInstallRoot" Value="[ProgramFiles64Folder]{APP}\"
        After="CostFinalize" Sequence="execute" />
    <CustomAction Id="OreachRejectCustomInstallRoot" Error="The virtual display edition must be installed under Program Files." />
    <CustomAction Id="OreachStageVirtualDisplay" Directory="System64Folder" Execute="deferred"
        Impersonate="no" Return="check"
        ExeCommand="&quot;[System64Folder]pnputil.exe&quot; /add-driver &quot;[ProgramFiles64Folder]{inf}&quot;" />
'''
    sequence = f'''
      <Custom Action="OreachRejectCustomInstallRoot" Before="InstallInitialize">{condition} AND NOT (INSTALLDIR ~= OreachMachineInstallRoot)</Custom>
      <Custom Action="OreachStageVirtualDisplay" Before="WriteRegistryValues">{condition}</Custom>'''
    changes = (
        ('    <Feature Id="DefaultFeature" Title="!(loc.MainFeatureTitle)" Level="1">',
         provision + '    <Feature Id="DefaultFeature" Title="!(loc.MainFeatureTitle)" Level="1">\n'
         '      <ComponentRef Id="OreachVirtualDisplayProvision"/>'),
        ('    <InstallExecuteSequence>', '    <InstallExecuteSequence>' + sequence),
    )
    for source, target in changes:
        if template.count(source) != 1:
            raise ValueError('当前 JDK 的 WiX 安装模板与虚拟显示装配不兼容')
        template = template.replace(source, target, 1)
    ET.fromstring(template)
    return template


def elevate_launcher(launcher, manifest_tool, manifest):
    resource = f'{launcher.name};#1'
    cwd = launcher.parent.absolute()
    manifest = manifest.absolute()
    subprocess.run([str(manifest_tool), '-nologo', f'-inputresource:{resource}', f'-out:{manifest}'], cwd=cwd, check=True)
    tree = ET.parse(manifest)
    level = tree.getroot().find(f'.//{{{ASM_V3}}}requestedExecutionLevel')
    if level is None or level.get('level') != 'asInvoker' or level.get('uiAccess') != 'false':
        raise ValueError('当前 jpackage 启动器的执行级别不符合已验证模板')
    level.set('level', 'requireAdministrator')
    tree.write(manifest, encoding='utf-8', xml_declaration=True)
    # jpackage 默认将启动器标为只读，仅在修改打包副本时解除。
    mode = launcher.stat().st_mode
    launcher.chmod(mode | stat.S_IWRITE)
    try:
        subprocess.run([str(manifest_tool), '-nologo', '-manifest', str(manifest), f'-outputresource:{resource}'], cwd=cwd, check=True)
    finally:
        launcher.chmod(mode)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--image', type=Path, required=True)
    parser.add_argument('--jdk', type=Path, required=True)
    parser.add_argument('--work', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    repo = Path(__file__).resolve().parent.parent
    version = next(line.split('=', 1)[1].strip() for line in (repo / 'gradle.properties').read_text('utf-8').splitlines()
                   if line.startswith('oreach.packageVersion='))
    kit = Path(os.environ['ProgramFiles(x86)']) / 'Windows Kits/10/bin'
    tools = sorted(kit.glob('10.*/x64/mt.exe'), key=lambda tool: tuple(map(int, tool.parent.parent.name.split('.'))))
    if not tools:
        raise ValueError('缺少 Windows SDK 的 x64 mt.exe')
    for member in ('oreach-vdd.exe', 'signed-assets.json', 'official-driver/MttVDD.inf',
                   'official-driver/MttVDD.dll', 'official-driver/mttvdd.cat'):
        if not (args.image / VDD / member).is_file():
            raise ValueError(f'安装镜像缺少已验签的虚拟显示资源 {member}')
    args.work.mkdir(parents=True)
    resources = args.work / 'wix'
    resources.mkdir()
    with zipfile.ZipFile(args.jdk / 'jmods/jdk.jpackage.jmod') as jmod:
        template = jmod.read('classes/jdk/jpackage/internal/resources/main.wxs').decode('utf-8')
    (resources / 'main.wxs').write_text(installer_template(template), encoding='utf-8', newline='\n')
    image = args.work / APP
    shutil.copytree(args.image, image)
    elevate_launcher(image / f'{APP}.exe', tools[-1], args.work / 'launcher.manifest')
    args.output.mkdir(parents=True, exist_ok=True)
    subprocess.run([
        str(args.jdk / 'bin/jpackage.exe'), '--type', 'exe', '--app-image', str(image),
        '--resource-dir', str(resources), '--dest', str(args.output), '--name', APP,
        '--app-version', version, '--vendor', 'chenming0v0', '--license-file', str(repo / 'LICENSE'),
        '--install-dir', APP, '--win-menu', '--win-menu-group', 'Chenova Oreach Control2', '--win-shortcut',
        '--win-upgrade-uuid', 'ecdbf438-bdbc-473d-9c94-f1d00d4da0bc',
    ], check=True)


if __name__ == '__main__':
    main()
