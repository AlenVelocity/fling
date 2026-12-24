# The pocket and the screen

At first the browser is the phone. The five things sticking out of it are
from one trip to Japan. Flick the print and the pocket gets out of the way.
Now the browser is the computer. The print comes in through the other edge
and the paper target shows where it went.

A throw has a direction and a speed. Let somebody aim again by touching a
spot on the target. Give them the other four landings here, with the same
print, so they can see what each one does. On the way back the pocket comes
up underneath the print. Nothing in the demo reads a file or the clipboard.

## One seam

The front of the pocket carries both the first line and the install notes.
Pull the seam up or press Download Fling. The guide lives on the same front.
Keep the header clear of the seam even at its highest point.

- The curve and both lines of stitching share one path. At rest it is a
  parabola. Under a finger it is the app’s Rope from
  [cloth.ts](../pc/src/cloth/cloth.ts), in a thousand units across the page.
- On a phone, keep the middle print large enough to pick up. A sideways
  swipe brings the outer prints within reach. Use the arrow keys on a print
  to do the same. Enter or Space throws, Escape comes back.
- Yellow first. The half disc changes sides and remembers the choice.
  Keep the app’s colours in [DESIGN.md](../DESIGN.md). Only things that
  stand off the page cast a shadow.

## The screen

[screen.ts](src/screen.ts) runs the five [desktop landings](../pc/src/landings).
Glass and Surface get a still of the drawn target. Slam uses the dent that
the app makes when it has no picture of the desktop. The only image read
back is the target canvas. The GPU draws what moves, then a plain print
takes over and the animation clock stops. Release the context when the
target goes away.

Without WebGL the browser moves the print into place. With reduced motion
it goes straight there. Keep the print, the aim and every download available
in both cases. The site is silent.

## Source material

The centre print is a detail of Katsushika Hokusai’s
[Under the Wave off Kanagawa](https://www.metmuseum.org/art/collection/search/45434)
(ca. 1830–32), The Metropolitan Museum of Art, H. O. Havemeyer Collection,
Bequest of Mrs. H. O. Havemeyer, 1929, JP1847. The Met marks the
[object](https://collectionapi.metmuseum.org/public/collection/v1/objects/45434)
as public domain and provides [the scan](https://images.metmuseum.org/CRDImages/as/original/DP130155.jpg)
under [Open Access](https://www.metmuseum.org/policies/image-resources)
([CC0](https://creativecommons.org/publicdomain/zero/1.0/)). The local WebP
is 1100 pixels wide. Canvas crops a square and mounts it in a cream border.
The same detail appears in the link preview and moves in the landings.

The other four prints and the lettering are Canvas and SVG shapes drawn in
code with LLM assistance. The GPU and the pocket take their pixels from
[the same five canvases](src/prints.ts).
The mark is [Fling’s small icon](../pc/app-icon-small.svg). The type is
[Gabarito by Naipe Foundry](https://github.com/naipefoundry/gabarito)
([OFL](public/Gabarito-LICENSE.txt)), served locally.

Capture [og.html](og.html) from the Vite server at 1200 × 630, 1×, in a fresh
browser profile for [the link preview](public/og.png). It uses the live pocket.
For a new release, check the asset names and signature in
[release.ts](src/release.ts). Switch off `testKey` only when the release-key
APK is available. The Mac command on the page names that same version.
Without an argument [install.sh](public/install.sh) follows GitHub’s latest
full release.
