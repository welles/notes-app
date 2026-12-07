# One Linux desktop app of the clients (Stickies, Aufgaben): a launcher, icon and desktop entry around the jars that
# desktop-dist.nix built for all apps in one Gradle run.
{
  lib,
  stdenvNoCC,
  jdk21,
  makeWrapper,
  makeDesktopItem,
  copyDesktopItems,
  libsecret,
  imagemagick,
  dist,
  runtimeLibs,
  # Package name, Gradle project folder in `dist` ("desktopApp"), main class, command / icon / WM_CLASS name
  pname,
  project,
  mainClass,
  bin,
  # SVG of the icon
  iconSvg,
  desktopName,
  comment,
  description,
  desktopActions ? { },
}:

let
  jdk = jdk21;
in
stdenvNoCC.mkDerivation {
  inherit pname;
  inherit (dist) version;
  dontUnpack = true;

  nativeBuildInputs = [ makeWrapper copyDesktopItems imagemagick ];

  installPhase = ''
    runHook preInstall
    mkdir -p $out/share/${bin} $out/share/icons/hicolor/256x256/apps
    ln -s ${dist}/${project}/lib $out/share/${bin}/lib
    magick -background none -density 384 ${iconSvg} -resize 256x256 \
      $out/share/icons/hicolor/256x256/apps/${bin}.png

    # Runs via XWayland under Wayland (AWT/X11 backend); secret-tool for the Secret Service.
    makeWrapper ${jdk}/bin/java $out/bin/${bin} \
      --add-flags "--add-opens java.desktop/sun.awt.X11=ALL-UNNAMED" \
      --add-flags "-Dnotes.version=${dist.version}" \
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

  # `nix build .#notes-desktop.mitmCache.updateScript` keeps working: the lock belongs to the shared build.
  passthru = { inherit dist; inherit (dist) mitmCache; };

  meta = {
    inherit description;
    mainProgram = bin;
    platforms = [ "x86_64-linux" ];
  };
}
