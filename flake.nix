{
  description = "Notes – personal notes app (server, Android, desktop)";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f (import nixpkgs {
        inherit system;
        config = {
          # Only needed for the Android SDK in the dev shell (androidenv bundles several unfree zips).
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      }));

      # Native libraries Compose Desktop (Skia/AWT) needs at runtime on Linux.
      desktopRuntimeLibs = pkgs: with pkgs; [
        libGL fontconfig freetype
        libx11 libxext libxrender libxtst libxi libxrandr libxcursor
      ];

      androidSdkFor = pkgs: (pkgs.androidenv.composeAndroidPackages {
        platformVersions = [ "37" ];
        buildToolsVersions = [ "36.0.0" "37.0.0" ];
        includeEmulator = false;
        includeSystemImages = false;
        includeNDK = false;
      }).androidsdk;
    in
    {
      # Desktop apps (Linux), built from source in one Gradle run (nix/desktop-dist.nix); dependencies pinned in
      # nix/desktop-deps.json. Update the lock after dependency changes:
      # nix build .#notes-desktop.mitmCache.updateScript -o update-deps && ./update-deps
      packages.x86_64-linux =
        let
          pkgs = (forAllSystems (p: p)).x86_64-linux;
          dist = pkgs.callPackage ./nix/desktop-dist.nix {
            src = ./.;
            # Every commit on main is a release: the version is its short hash
            version = self.shortRev or self.dirtyShortRev or "dev";
          };
          desktopApp = args: pkgs.callPackage ./nix/desktop-app.nix ({
            inherit dist;
            runtimeLibs = desktopRuntimeLibs pkgs;
          } // args);
          # Stickies: command, icon and WM_CLASS "notes" (unchanged, existing installs keep their data).
          notes-desktop = desktopApp {
            pname = "notes-desktop";
            project = "desktopApp";
            mainClass = "dev.welles.notes.desktop.MainKt";
            bin = "notes";
            iconSvg = ./server/Notes.Server/wwwroot/favicon.svg;
            desktopName = "Stickies";
            comment = "Notizzettel auf dem Desktop";
            description = "Stickies – sticky notes on the desktop (Notes client)";
            desktopActions.capture = {
              name = "Schnell notieren";
              exec = "notes --capture";
            };
          };
          # Aufgaben: its own command, directories, keyring entry and WM_CLASS "notes-tasks".
          tasks-desktop = desktopApp {
            pname = "tasks-desktop";
            project = "tasksDesktopApp";
            mainClass = "dev.welles.notes.tasks.desktop.MainKt";
            bin = "notes-tasks";
            iconSvg = ./clients/tasksDesktopApp/notes-tasks.svg;
            desktopName = "Aufgaben";
            comment = "Aufgabenliste";
            description = "Aufgaben – to-do list on the desktop (Notes client)";
          };
        in
        {
          inherit notes-desktop tasks-desktop;
          default = notes-desktop;
        };

      apps.x86_64-linux = {
        default = {
          type = "app";
          program = "${self.packages.x86_64-linux.notes-desktop}/bin/notes";
        };
        tasks-desktop = {
          type = "app";
          program = "${self.packages.x86_64-linux.tasks-desktop}/bin/notes-tasks";
        };
      };

      devShells = forAllSystems (pkgs:
        let
          jdk = pkgs.jdk21;
          androidSdk = androidSdkFor pkgs;
        in
        {
          # Server + desktop client (no Android SDK, small).
          default = pkgs.mkShell {
            packages = [ pkgs.dotnet-sdk_10 jdk ];
            JAVA_HOME = jdk.home;
            LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath (desktopRuntimeLibs pkgs);
            DOTNET_CLI_TELEMETRY_OPTOUT = "1";
            DOTNET_ROOT = "${pkgs.dotnet-sdk_10}/share/dotnet";
          };

          # Everything including the Android SDK: `nix develop .#android`
          android = pkgs.mkShell {
            packages = [ pkgs.dotnet-sdk_10 jdk androidSdk ];
            JAVA_HOME = jdk.home;
            LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath (desktopRuntimeLibs pkgs);
            ANDROID_HOME = "${androidSdk}/libexec/android-sdk";
            ANDROID_SDK_ROOT = "${androidSdk}/libexec/android-sdk";
            # The aapt2 binary AGP downloads from Maven is not NixOS-compatible; use the SDK's one.
            GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${androidSdk}/libexec/android-sdk/build-tools/37.0.0/aapt2";
            DOTNET_CLI_TELEMETRY_OPTOUT = "1";
            DOTNET_ROOT = "${pkgs.dotnet-sdk_10}/share/dotnet";
          };
        });
    };
}
