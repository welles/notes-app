# One Linux desktop app of the clients (Stickies, Aufgaben), built from source with the Gradle project `gradleProject`.
# Both apps share one dependency lock (desktop-deps.json), recorded by building both distributions.
{
  lib,
  stdenv,
  gradle_9,
  jdk21,
  makeWrapper,
  makeDesktopItem,
  copyDesktopItems,
  libsecret,
  imagemagick,
  src,
  version,
  runtimeLibs,
  # Package name, Gradle project (":desktopApp"), main class, command / icon / WM_CLASS name
  pname,
  gradleProject,
  mainClass,
  bin,
  # SVG of the icon, relative to the repository root
  iconSvg,
  desktopName,
  comment,
  description,
  desktopActions ? { },
}:

let
  gradle = gradle_9;
  jdk = jdk21;
in
stdenv.mkDerivation (finalAttrs: {
  inherit pname version;

  # Only the client sources (plus the server's icon) – changes elsewhere don't rebuild the package.
  src = lib.fileset.toSource {
    root = src;
    fileset = lib.fileset.unions [
      (lib.fileset.difference (src + "/clients") (lib.fileset.unions [
        (lib.fileset.maybeMissing (src + "/clients/.gradle"))
        (lib.fileset.maybeMissing (src + "/clients/.kotlin"))
        (lib.fileset.maybeMissing (src + "/clients/build"))
      ]))
      (src + "/server/Notes.Server/wwwroot/favicon.svg")
    ];
  };
  sourceRoot = "${finalAttrs.src.name}/clients";

  nativeBuildInputs = [ gradle makeWrapper copyDesktopItems imagemagick ];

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
  gradleBuildTask = "${gradleProject}:nixDistribution";
  # Record the real build of both apps, so one lock serves both packages: KSP resolves its processor at execution time
  # (detached configuration).
  gradleUpdateTask = ":desktopApp:nixDistribution :tasksDesktopApp:nixDistribution";
  doCheck = false;

  installPhase = ''
    runHook preInstall
    mkdir -p $out/share/${bin} $out/share/icons/hicolor/256x256/apps
    cp -r ${lib.removePrefix ":" gradleProject}/build/nix/lib $out/share/${bin}/lib
    magick -background none -density 384 ../${iconSvg} -resize 256x256 \
      $out/share/icons/hicolor/256x256/apps/${bin}.png

    # Runs via XWayland under Wayland (AWT/X11 backend); secret-tool for the Secret Service.
    makeWrapper ${jdk}/bin/java $out/bin/${bin} \
      --add-flags "--add-opens java.desktop/sun.awt.X11=ALL-UNNAMED" \
      --add-flags "-Dnotes.version=${version}" \
      --add-flags "-cp '$out/share/${bin}/lib/*' ${mainClass}" \
      --prefix LD_LIBRARY_PATH : ${lib.makeLibraryPath runtimeLibs} \
      --prefix PATH : ${lib.makeBinPath [ libsecret ]} \
      --set-default GDK_BACKEND x11 \
      --unset WAYLAND_DISPLAY
    runHook postInstall
  '';

  desktopItems = [
    (makeDesktopItem {
      name = bin;
      inherit desktopName comment;
      exec = bin;
      icon = bin;
      startupWMClass = bin;
      categories = [ "Office" "Utility" ];
      actions = desktopActions;
    })
  ];

  meta = {
    inherit description;
    mainProgram = bin;
    platforms = [ "x86_64-linux" ];
  };
})
