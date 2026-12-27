"""Regenerate Docker dependencies after mvn clean package (Python 3)."""

import hashlib
import sys
import zipfile
from pathlib import Path


def digest(data):
    return hashlib.sha256(data).hexdigest()


def generate(jar, paths):
    with zipfile.ZipFile(jar) as archive:
        lines = archive.read("BOOT-INF/classpath.idx").decode().splitlines()
        for line in lines:
            entry = line.strip()[3:-1]
            # Spring Boot embeds this tool for executable JAR mode only.
            if entry.startswith("BOOT-INF/lib/spring-boot-jarmode-tools-"):
                continue
            sha = digest(archive.read(entry))
            name = Path(entry).name
            path = paths(name, sha)
            if not path or not path.endswith("/" + name):
                raise ValueError(f"No matching Maven artifact for {name}")
            yield f"{sha}  {path}"


if __name__ == "__main__":
    repo = Path.home() / ".m2/repository" if len(sys.argv) == 1 else Path(sys.argv[1])

    def resolve(name, sha):
        return next(
            (
                p.relative_to(repo).as_posix()
                for p in repo.rglob(name)
                if digest(p.read_bytes()) == sha
            ),
            None,
        )

    (jar,) = Path("target").glob("taskflow-*.jar")
    pom = Path("pom.xml").read_bytes().replace(b"\r\n", b"\n")
    lines = [digest(pom) + "  pom.xml", *generate(jar, resolve)]
    Path("runtime.lock").write_bytes(("\n".join(lines) + "\n").encode())
