#!/usr/bin/env python3
"""不用 kz 准备 Kizuna 工作区：克隆缺的兄弟仓，按顺序编出编译要读的 JAR。

各仓的 settings 按「上一级目录/仓名」找兄弟仓：源码依赖由 Gradle 组合构建自己编，
但有的仓编译时直接读别的仓 build/libs 里的 JAR，那些 JAR 要先编出来。
本脚本读本仓和各兄弟仓的 Gradle 脚本，规则和维护者用的 kz 相同。

在要编的仓目录里运行：
  python3 ../Kizuna-Meridian-Mod-Framework/scripts/siblings.py          单测和构建所需
  python3 ../Kizuna-Meridian-Mod-Framework/scripts/siblings.py --all    GameTest、客户端验收所需：清单里全部仓
  加 --dry-run 只列出要做的事（还没克隆的仓读不到它的依赖，所以只到本仓直接依赖这一层）。
"""

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

FRAMEWORK = Path(__file__).resolve().parents[1]
CODE = FRAMEWORK.parent
MANIFEST = json.loads((FRAMEWORK / 'scripts/assembly.json').read_text(encoding='utf-8'))
REPOSITORIES = {repository['id']: repository for repository in MANIFEST['repositories']}
BY_DIRECTORY = {repository['directory']: repository_id for repository_id, repository in REPOSITORIES.items()}
REMOTE = 'https://github.com/Kizunad/{}.git'

INCLUDE_SOURCE = re.compile(r"includeSource\('([a-z0-9-]+)'")
# 直接读别的仓目录里的文件（proto 等），或把别的仓的产物目录当 flatDir 仓库。
DIRECTORY_READ = re.compile(r"kizunaWorkspace\.directory\('([a-z0-9-]+)'\)")
FLAT_DIRECTORY = re.compile(r"flatDir\b.*kizunaWorkspace\.(?:artifact|directory)\('([a-z0-9-]+)'")
# 主源码集和测试夹具编译时用 files(kizunaWorkspace.artifact(...)) 读的别的仓 JAR。
COMPILE_FILES = re.compile(r"\b(?:compileOnly|implementation|api|compileOnlyApi|testFixturesCompileOnly"
                           r"|testFixturesImplementation|testFixturesApi)\s+files\(")
ARTIFACT_READ = re.compile(r"kizunaWorkspace\.artifact\('([a-z0-9-]+)'")


def directory(repository_id):
    return CODE / REPOSITORIES[repository_id]['directory']


def arguments_at(content, start):
    # files( 后面到配对的右括号为止；参数可以跨行。
    depth = 1
    for position in range(start, len(content)):
        if content[position] == '(':
            depth += 1
        elif content[position] == ')':
            depth -= 1
            if depth == 0:
                return content[start:position]
    return content[start:]


def gradle_scripts(root):
    listed = subprocess.run(['git', '-C', str(root), 'ls-files', '-z', '--', '*.gradle'],
                            capture_output=True, check=True).stdout
    return [root / name.decode() for name in listed.split(b'\0') if name and (root / name.decode()).is_file()]


def compile_reads(root, modules):
    # 只看清单模块自己的 build.gradle；clienttest、gametest 子工程里的读取只在运行测试时用到。
    found = set()
    for module in modules:
        script = root / module['path'] / 'build.gradle'
        if script.is_file():
            content = script.read_text(encoding='utf-8')
            for match in COMPILE_FILES.finditer(content):
                found.update(ARTIFACT_READ.findall(arguments_at(content, match.end())))
    return found & set(REPOSITORIES)


def flat_reads(root):
    # flatDir 把别的仓的 build/libs 当本地仓库：那个仓的 JAR 也得先编出来。
    found = set()
    for script in gradle_scripts(root):
        found.update(FLAT_DIRECTORY.findall(script.read_text(encoding='utf-8')))
    return found & set(REPOSITORIES)


def dependencies(root, modules):
    found = set(INCLUDE_SOURCE.findall((root / 'settings.gradle').read_text(encoding='utf-8')))
    for script in gradle_scripts(root):
        found.update(DIRECTORY_READ.findall(script.read_text(encoding='utf-8')))
    return (found | flat_reads(root) | compile_reads(root, modules)) & set(REPOSITORIES)


def clone(repository_id, dry_run):
    target = directory(repository_id)
    if target.exists():
        return
    name = REPOSITORIES[repository_id]['directory']
    print(f'克隆 {name}', flush=True)
    if not dry_run:
        subprocess.run(['git', 'clone', REMOTE.format(name), str(target)], check=True)


class Workspace:
    """已克隆各仓的依赖和要先编好的 JAR；边克隆边往下读。"""

    def __init__(self, dry_run):
        self.dry_run = dry_run
        self.direct = {}

    def read(self, repository_id, root=None, modules=None):
        if repository_id not in self.direct:
            root = root or directory(repository_id)
            modules = modules if modules is not None else REPOSITORIES[repository_id]['modules']
            if root.exists():
                jars = compile_reads(root, modules) | flat_reads(root)
                self.direct[repository_id] = (dependencies(root, modules) - {repository_id}, jars - {repository_id})
            else:
                self.direct[repository_id] = (set(), set())
        return self.direct[repository_id]

    def closure(self, repository_id):
        # 克隆后才能读它的脚本，所以边克隆边往下找。
        found, pending = set(), sorted(self.read(repository_id)[0])
        while pending:
            dependency = pending.pop()
            if dependency in found:
                continue
            found.add(dependency)
            clone(dependency, self.dry_run)
            pending.extend(sorted(self.read(dependency)[0] - found))
        return found

    def jars_needed(self, repository_id):
        # 本仓和它整条依赖链上任何一个仓编译或配置时读的 JAR。
        needed = set()
        for member in self.closure(repository_id) | {repository_id}:
            needed |= self.read(member)[1]
        return needed - {repository_id}


def build_order(workspace, wanted):
    # 一个仓要读的 JAR 先编；其余照清单顺序。
    ordered, visiting = [], set()

    def visit(repository_id):
        if repository_id in ordered or repository_id in visiting:
            return
        visiting.add(repository_id)
        for read in sorted(workspace.jars_needed(repository_id) & wanted):
            visit(read)
        visiting.discard(repository_id)
        ordered.append(repository_id)

    for repository_id in REPOSITORIES:
        if repository_id in wanted:
            visit(repository_id)
    return ordered


def jar_tasks(repository_id):
    repository = REPOSITORIES[repository_id]
    tasks = [f":{module['path']}:jar" if module['path'] else ':jar' for module in repository['modules']]
    tasks += [f':{path}:testFixturesJar' for path in repository.get('kz', {}).get('testFixtures', [])]
    return tasks


def build(repository_id, dry_run):
    root = directory(repository_id)
    gradlew = root / 'gradlew'
    command = ([str(gradlew)] if gradlew.stat().st_mode & 0o111 else ['sh', str(gradlew)]) if not dry_run else ['./gradlew']
    command += ['--console=plain', *jar_tasks(repository_id)]
    print(f"编 JAR：{REPOSITORIES[repository_id]['directory']}：{' '.join(command[-len(jar_tasks(repository_id)):])}", flush=True)
    if not dry_run:
        subprocess.run(command, cwd=root, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--all', action='store_true', help='克隆清单里全部仓并编出全部安装 JAR（跑 GameTest、客户端验收用）')
    parser.add_argument('--dry-run', action='store_true', help='只列出要克隆和要编的，不执行')
    arguments = parser.parse_args()

    here = Path.cwd().resolve()
    if here.parent != CODE:
        sys.exit(f'请在和 {FRAMEWORK.name} 同一层的仓目录里运行（当前：{here}）')
    own = BY_DIRECTORY.get(here.name) or here.name
    modules = REPOSITORIES[own]['modules'] if own in REPOSITORIES else [{'path': ''}]
    workspace = Workspace(arguments.dry_run)
    workspace.read(own, here, modules)
    if arguments.all:
        for repository_id in REPOSITORIES:
            clone(repository_id, arguments.dry_run)
        needed = set(REPOSITORIES) - {own}
        to_build = set(needed)
    else:
        needed = workspace.closure(own)
        to_build = workspace.jars_needed(own)
    for repository_id in build_order(workspace, to_build):
        build(repository_id, arguments.dry_run)
    print(f'就绪：兄弟仓 {len(needed)} 个，编了 JAR 的 {len(to_build)} 个。接着在本仓运行 ./gradlew test 或 ./gradlew build。')


if __name__ == '__main__':
    main()
