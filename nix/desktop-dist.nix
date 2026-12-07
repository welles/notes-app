# The Linux desktop apps of the clients (Stickies, Aufgaben), built from source in ONE Gradle run: two separate builds
# would run in parallel under Nix and double the memory (and time). The packages (desktop-app.nix) only wrap the jars.
# Dependencies pinned in desktop-deps.json.
{
  lib,
  stdenv,
  gradle_9,
  jdk21,
  src,
  version,
}:

let
  gradle = gradle_9;
  jdk = jdk21;
  # Gradle project → output folder
  projects = [ "desktopApp" "tasksDesktopApp" ];
in
stdenv.mkDerivation (finalAttrs: {
  pname = "notes-desktop-dist";
  inherit version;

  # Only the client sources – changes elsewhere don't rebuild the apps.
  src = lib.fileset.toSource {
    root = src;
    fileset = lib.fileset.difference (src + "/clients") (lib.fileset.unions [
      (lib.fileset.maybeMissing (src + "/clients/.gradle"))
      (lib.fileset.maybeMissing (src + "/clients/.kotlin"))
      (lib.fileset.maybeMissing (src + "/clients/build"))
    ]);
  };
  sourceRoot = "${finalAttrs.src.name}/clients";

  nativeBuildInputs = [ gradle ];

  mitmCache = gradle.fetchDeps {
    pkg = finalAttrs.finalPackage;
    data = ./desktop-deps.json;
  };

  # Build outputs of other modules (build/ dirs of a dirty checkout) must not leak in.
  preBuild = ''
    find . -name build -type d -prune -exec rm -rf {} +
  '';

  gradleFlags = [
    "-Pnotes.desktopOnly=true"
    "-Pnotes.versionName=${version}"
    "-Dorg.gradle.java.home=${jdk}"
    "-Dorg.gradle.java.installations.auto-download=false"
    "--no-configuration-cache"
    "--no-parallel"
    "-Dorg.gradle.workers.max=2"
  ];
  # The real build of both apps also records the lock (KSP resolves its processor at execution time).
  gradleBuildTask = map (p: ":${p}:nixDistribution") projects;
  gradleUpdateTask = finalAttrs.gradleBuildTask;
  # nixpkgs appends --parallel unless told otherwise; both apps at once would double the memory.
  enableParallelBuilding = false;
  enableParallelUpdating = false;
  doCheck = false;

  installPhase = ''
    runHook preInstall
    ${lib.concatMapStrings (p: ''
      mkdir -p $out/${p}
      cp -r ${p}/build/nix/lib $out/${p}/lib
    '') projects}
    runHook postInstall
  '';

  meta.platforms = [ "x86_64-linux" ];
})
