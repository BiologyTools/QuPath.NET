# QuPath.NET

QuPath.NET is an experimental BiologyTools project for calling QuPath APIs from C#. It uses IKVM to compile the Java libraries from [QuPath 0.4.4](https://github.com/qupath/qupath/releases/tag/v0.4.4) into .NET assemblies. API names follow the original Java packages, including `qupath.lib.regions`, `qupath.lib.roi`, and `org.openslide`.

## Read a region from a whole-slide image

This example uses QuPath to define a rectangular region of interest and OpenSlide to read its pixels at full resolution. It reads at most 256 × 256 pixels and prints the slide dimensions, pyramid level count, and first ARGB pixel.

Use the **.NET 10 SDK on Windows x64**. Put `QuPath.NET.1.0.1-preview.2.nupkg` and `IKVM17.8.15.5-java17.8-qupath.nupkg` in a local NuGet feed folder. These are preview packages, so you need access to the package files or a feed that provides both versions.

```powershell
dotnet new console -n SlideInfo -f net10.0 --no-restore
Set-Location SlideInfo
dotnet add package QuPath.NET --version 1.0.1-preview.2 --no-restore
dotnet restore -r win-x64 --source "C:\packages\qupath" --source https://api.nuget.org/v3/index.json
```

Replace `C:\packages\qupath` with your local feed path. Add any additional feeds that supply the dependencies in your IKVM17 bundle. For an offline restore, use only local feeds containing all required packages.

Replace `Program.cs` with the following code.

```csharp
using org.openslide;
using qupath.lib.regions;
using qupath.lib.roi;

if (args.Length != 1)
{
    Console.Error.WriteLine("Usage: dotnet run -- <slide-path>");
    return 1;
}

var slide = new OpenSlide(new java.io.File(Path.GetFullPath(args[0])));
try
{
    long slideWidth = slide.getLevel0Width();
    long slideHeight = slide.getLevel0Height();
    int width = (int)Math.Min(256, slideWidth);
    int height = (int)Math.Min(256, slideHeight);

    var roi = ROIs.createRectangleROI(0, 0, width, height, ImagePlane.getDefaultPlane());
    var pixels = new int[width * height];
    slide.paintRegionARGB(pixels, 0, 0, 0, width, height);

    Console.WriteLine($"Slide: {slideWidth} x {slideHeight}, {slide.getLevelCount()} levels");
    Console.WriteLine($"QuPath ROI: {roi.getBoundsWidth():0} x {roi.getBoundsHeight():0}");
    Console.WriteLine($"First pixel: 0x{pixels[0]:X8}");
}
finally
{
    slide.close();
}

return 0;
```

Run the app with a local slide supported by OpenSlide.

```powershell
dotnet run -r win-x64 --no-restore -- "C:\slides\example.svs"
```

Output from a 256 × 256 test TIFF with two pyramid levels looked like this.

```text
Slide: 256 x 256, 2 levels
QuPath ROI: 256 x 256
First pixel: 0xFF1860A8
```

## Package and desktop status

- The library package contains `QuPath.Core.dll`, `QuPath.Core.Processing.dll`, `QuPath.Java.Dependencies.dll`, `OpenSlide.dll`, and the Windows x64 OpenSlide native libraries.
- The desktop launcher is a separate integration that adds `qupath-app` and JavaFX 19. The QuPath window has launched under IKVM on Windows. The example above exercises slide reading through the library API. Opening slides through the desktop viewer still needs a separate end-to-end check.
- If NuGet reports `NU1101` for `IKVM17`, check that your configured feeds contain the exact `8.15.5-java17.8-qupath` build.

## Upstream and license

QuPath.NET builds on the work of the QuPath team and contributors. See the [upstream QuPath project](https://github.com/qupath/qupath) and its [citation guidance](https://qupath.readthedocs.io/en/0.4/docs/intro/citing.html). See [LICENSE](LICENSE) for GPL-3.0 terms. Discussion is welcome on the [Image.sc QuPath forum](https://forum.image.sc/tag/qupath).
