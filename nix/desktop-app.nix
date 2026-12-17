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
  glib,
  fontconfig,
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

    # Runs via XWayland under Wayland (AWT/X11 backend); secret-tool for the Secret Service, gdbus/gsettings for dark mode and the desktop's
    # font, fc-match for the fontconfig font.
    # Cinnamon still sets GNOME_DESKTOP_SESSION_ID ("this-is-deprecated"); AWT then takes the desktop for GNOME Shell and
    # switches the tray off although Cinnamon has one. On GNOME itself XDG_CURRENT_DESKTOP keeps it off.
    makeWrapper ${jdk}/bin/java $out/bin/${bin} \
      --add-flags "--add-opens java.desktop/sun.awt.X11=ALL-UNNAMED" \
      --add-flags "-Dnotes.version=${dist.version}" \
      --add-flags "-cp '$out/share/${bin}/lib/*' ${mainClass}" \
      --prefix LD_LIBRARY_PATH : ${lib.makeLibraryPath runtimeLibs} \
      --prefix PATH : ${lib.makeBinPath [ libsecret glib fontconfig ]} \
      --set-default GDK_BACKEND x11 \
      --unset WAYLAND_DISPLAY \
      --unset GNOME_DESKTOP_SESSION_ID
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
