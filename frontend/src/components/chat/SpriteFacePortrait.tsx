import React, { useEffect, useId, useRef, useState } from 'react';
import { Animated, Easing, Image, StyleSheet, View, type ImageSourcePropType } from 'react-native';
import Svg, { Defs, Ellipse, Image as SvgImage, Mask, RadialGradient, Stop } from 'react-native-svg';
import { getCinemaFaceMotion, type CinemaFaceMotionPreset } from '../../assets/cinemaFaceMotion';
import { prefetchRemoteFaceImages } from '../../assets/cinemaImageLoading';
import { NIA_BLINK_DURATION_MS, NIA_BLINK_THRESHOLDS, NIA_MOUTH_BY_MOOD, NIA_BROWS_BY_MOOD, niaFaceMood } from '../../assets/niaFaceMotion';

export function SpriteFacePortrait({ characterId, ...props }: { characterId: string; expression: number; motionEnabled: boolean }) {
  const preset = getCinemaFaceMotion(characterId);
  return preset ? <AnimatedSpriteFace key={characterId} {...props} preset={preset} /> : null;
}
function AnimatedSpriteFace({ expression, motionEnabled, preset }: { expression: number; motionEnabled: boolean; preset: CinemaFaceMotionPreset }) {
  const id = `face${useId().replace(/[^a-zA-Z0-9]/g, '')}`;
  const mood = niaFaceMood(expression);
  const browPatch = mood === 'shy' || mood === 'worried' ? preset.browPatches?.[mood] : undefined;
  const browRegions = mood === 'shy' ? preset.shyBrows ?? preset.regions.brows : mood === 'worried' ? preset.worriedBrows ?? preset.regions.brows : preset.regions.brows;
  const [baseLoaded, setBaseLoaded] = useState(false);
  useEffect(() => {
    const sources = new Set([preset.base, preset.silhouette, preset.openEyes, preset.shyFace, preset.shyMouthImage, preset.shyMouthBackground, preset.surprise,
      ...Object.values(preset.browPatches ?? {}).map(patch => patch.source), ...preset.blink, ...Object.values(preset.mouths), ...Object.values(preset.brows)]);
    void prefetchRemoteFaceImages(sources);
  }, [preset]);
  // Keep the full portrait outside Android SVG mask/opacity compositing.
  // Each facial layer owns its SVG surface so mask state cannot affect siblings.
  const eyes = mood === 'surprised' ? preset.surprise : preset.openEyes;
  return <View style={[styles.fill, { opacity: preset.cleanBase && !baseLoaded ? 0 : 1 }]}>
    <Image source={preset.base} resizeMode="contain" fadeDuration={0} style={[styles.fill, !!preset.silhouette && { opacity: 0 }]} accessible={false} onLoad={() => setBaseLoaded(true)} />
    {preset.silhouette && <SilhouetteBase base={preset.base} silhouette={preset.silhouette} id={`${id}outline`} />}
    <View style={[StyleSheet.absoluteFill, { opacity: baseLoaded ? 1 : 0 }]} pointerEvents="none">
    <FaceLayer source={mood === 'shy' && preset.shyFace ? preset.shyFace : preset.brows[NIA_BROWS_BY_MOOD[mood]]}
      regions={browPatch ? browRegions.slice(1) : browRegions} feather={mood === 'worried' && preset.worriedBrows ? 0.86 : mood === 'shy' && preset.shyBrows ? 0.7 : 0.65} id={`${id}brows`} />
    {browPatch && <FaceLayer source={browPatch.source} regions={[browPatch.region]} imageRect={browPatch.rect} rotation={browPatch.rotation} feather={0.9} id={id + 'browPatch'} />}
    <FaceLayer source={preset.cleanBase ? (mood === 'shy' ? preset.mouths.shy ?? preset.mouths.calm : preset.mouths[NIA_MOUTH_BY_MOOD[mood]]) : mood === 'shy' && preset.shyMouthImage ? preset.shyMouthBackground ?? preset.mouths.sad : preset.mouths[mood === 'shy' ? 'calm' : NIA_MOUTH_BY_MOOD[mood]]}
      regions={preset.regions.mouth} feather={preset.cleanBase ? 0.65 : 0.78} id={`${id}mouthBase`} />
    {mood === 'shy' && preset.shyFace && <FaceLayer source={preset.shyMouthImage ?? preset.shyFace}
      regions={preset.shyMouth ?? preset.regions.mouth.map(([x,y,rx,ry]) => [x,y,rx,ry * 0.52] as const)} feather={preset.shyMouth ? 0.8 : 0.64} id={`${id}mouth`} />}
    {eyes && eyes !== preset.base && <FaceLayer source={eyes} regions={preset.regions.eyes} feather={preset.eyeFeather} id={`${id}eyes`} />}
    <BlinkingEyes preset={preset} motionEnabled={motionEnabled && baseLoaded} id={`${id}blink`} />
    {mood === 'shy' && <Blush regions={preset.cheeks ?? []} id={`${id}blush`} />}
    </View>
  </View>;
}
const SilhouetteBase = React.memo(function SilhouetteBase({ base, silhouette, id }: {
  base: ImageSourcePropType; silhouette: ImageSourcePropType; id: string;
}) {
  return <Svg width="100%" height="100%" viewBox="0 0 1024 1536" style={StyleSheet.absoluteFill} accessible={false}>
    <Defs><Mask id={id} x="0" y="0" width="1024" height="1536" maskUnits="userSpaceOnUse" maskType="alpha">
      <SvgImage href={Image.resolveAssetSource(silhouette)} width="1024" height="1536" />
    </Mask></Defs>
    <SvgImage href={Image.resolveAssetSource(base)} width="1024" height="1536" mask={`url(#${id})`} />
  </Svg>;
});
function BlinkingEyes({ preset, motionEnabled, id }: { preset: CinemaFaceMotionPreset; motionEnabled: boolean; id: string }) {
  const progress = useRef(new Animated.Value(1)).current;
  useEffect(() => {
    void prefetchRemoteFaceImages(preset.blink);
  }, [preset]);
  useEffect(() => {
    let disposed = false;
    let timer: ReturnType<typeof setTimeout>;
    progress.setValue(1);
    if (!motionEnabled) return;
    function schedule() {
      timer = setTimeout(() => {
        if (disposed) return;
        progress.setValue(0);
        Animated.timing(progress, { toValue: 1, duration: NIA_BLINK_DURATION_MS,
          easing: Easing.linear, useNativeDriver: true, isInteraction: false }).start(({ finished }) => {
          if (finished && !disposed) schedule();
        });
      }, 3500 + Math.random() * 3000);
    }
    schedule();
    return () => { disposed = true; clearTimeout(timer); progress.stopAnimation(); progress.setValue(1); };
  }, [motionEnabled, progress]);
  return <View style={StyleSheet.absoluteFill} pointerEvents="none">
    {preset.blink.map((source, index) => {
      const inputRange: number[] = [], outputRange: number[] = [];
      const frames = [1,2,3,4,3,2,1];
      NIA_BLINK_THRESHOLDS.forEach((end, i) => {
        if (frames[i] !== index + 1) return;
        const start = i === 0 ? 0 : NIA_BLINK_THRESHOLDS[i - 1];
        if (inputRange.length === 0 && start > 0) { inputRange.push(0); outputRange.push(0); }
        if (start > 0) { inputRange.push(start - 0.0001); outputRange.push(0); }
        inputRange.push(start, end - 0.0001, end); outputRange.push(1,1,0);
      });
      if (inputRange[inputRange.length - 1] < 1) { inputRange.push(1); outputRange.push(0); }
      return <Animated.View key={index} style={[StyleSheet.absoluteFill, { opacity: progress.interpolate({ inputRange, outputRange }) }]}>
        <FaceLayer source={source} regions={preset.regions.eyes} feather={preset.eyeFeather} id={`${id}${index}`} />
      </Animated.View>;
    })}
  </View>;
}

const FaceLayer = React.memo(function FaceLayer({ source, regions, id, feather = 0.94, imageRect = [0,0,1024,1536], rotation = 0 }: { rotation?: number; imageRect?: readonly [number, number, number, number]; feather?: number; source: ImageSourcePropType; regions: CinemaFaceMotionPreset['regions']['eyes']; id: string }) {
  return <Svg width="100%" height="100%" viewBox="0 0 1024 1536" style={StyleSheet.absoluteFill} accessible={false}>
    <Defs>
      <RadialGradient id={`${id}feather`} cx="50%" cy="50%" rx="50%" ry="50%">
        <Stop offset="0" stopColor="white" stopOpacity="1" />
        <Stop offset={feather} stopColor="white" stopOpacity="1" />
        <Stop offset="1" stopColor="white" stopOpacity="0" />
      </RadialGradient>
      <Mask id={`${id}mask`} x="0" y="0" width="1024" height="1536" maskUnits="userSpaceOnUse">
        {regions.map(([cx,cy,rx,ry],index) => <Ellipse key={index} cx={cx} cy={cy} rx={rx} ry={ry} transform={`rotate(${rotation} ${cx} ${cy})`} fill={`url(#${id}feather)`} />)}
      </Mask>
    </Defs>
    <SvgImage href={Image.resolveAssetSource(source)} x={imageRect[0]} y={imageRect[1]} width={imageRect[2]} height={imageRect[3]} preserveAspectRatio="none" mask={`url(#${id}mask)`} />
  </Svg>;
});
function Blush({ regions, id }: { regions: CinemaFaceMotionPreset['regions']['eyes']; id: string }) {
  return <Svg width="100%" height="100%" viewBox="0 0 1024 1536" style={StyleSheet.absoluteFill} accessible={false}>
    <Defs><RadialGradient id={id} cx="50%" cy="50%" rx="50%" ry="50%">
      <Stop offset="0" stopColor="#f47f96" stopOpacity="0.24" />
      <Stop offset="0.45" stopColor="#f47f96" stopOpacity="0.12" />
      <Stop offset="1" stopColor="#f47f96" stopOpacity="0" />
    </RadialGradient></Defs>
    {regions.map(([cx,cy,rx,ry],i) => <Ellipse key={i} cx={cx} cy={cy + 8} rx={rx * 1.1} ry={ry} fill={`url(#${id})`} />)}
  </Svg>;
}
const styles = StyleSheet.create({ fill: { width: '100%', height: '100%' } });
