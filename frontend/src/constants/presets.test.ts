import { describe, expect, it } from 'vitest';
import {
  ACTIVITY_LIST,
  ACTIVITY_PRESETS,
  formatRegionLabel,
  getDefaultSurfacesForActivity,
  SURFACE_CATEGORY_ORDER,
  SURFACE_META,
} from './presets';

describe('activity and surface presets', () => {
  it('defines all 5 Phase 1 activities with sensible surface defaults', () => {
    expect(ACTIVITY_LIST).toHaveLength(5);

    expect(ACTIVITY_PRESETS.ROAD.surfaces.asphalt).toBe('PREFER');
    expect(ACTIVITY_PRESETS.ROAD.surfaces.dirtForest).toBe('AVOID');
    expect(ACTIVITY_PRESETS.ROAD.avoidBusyRoads).toBe(true);

    expect(ACTIVITY_PRESETS.GRAVEL.surfaces.compactedGravel).toBe('PREFER');
    expect(ACTIVITY_PRESETS.GRAVEL.surfaces.asphalt).toBe('ALLOW');

    expect(ACTIVITY_PRESETS.MTB.surfaces.asphalt).toBe('AVOID');
    expect(ACTIVITY_PRESETS.MTB.surfaces.dirtForest).toBe('PREFER');

    expect(ACTIVITY_PRESETS.RUN.surfaces.dirtForest).toBe('PREFER');
    expect(ACTIVITY_PRESETS.WALK.surfaces.paving).toBe('PREFER');
  });

  it('returns fresh cloned surface objects so mutations do not leak into presets', () => {
    const copy = getDefaultSurfacesForActivity('ROAD');
    copy.asphalt = 'AVOID';
    expect(ACTIVITY_PRESETS.ROAD.surfaces.asphalt).toBe('PREFER');
  });

  it('covers all 6 surface categories with distinct map styling and dashed UNKNOWN', () => {
    expect(SURFACE_CATEGORY_ORDER).toHaveLength(6);
    for (const cat of SURFACE_CATEGORY_ORDER) {
      expect(SURFACE_META[cat].label.length).toBeGreaterThan(0);
      expect(SURFACE_META[cat].color).toMatch(/^#[0-9a-f]{6}$/i);
    }
    expect(SURFACE_META.UNKNOWN.dashed).toBe(true);
  });

  it('formats Polish region labels nicely including poland -> Polska', () => {
    expect(formatRegionLabel('poland')).toBe('Polska');
    expect(formatRegionLabel('POLAND')).toBe('Polska');
    expect(formatRegionLabel('podkarpackie')).toBe('Podkarpackie');
    expect(formatRegionLabel('malopolskie')).toBe('Małopolskie');
    expect(formatRegionLabel('slaskie')).toBe('Śląskie');
    expect(formatRegionLabel('custom')).toBe('Custom');
    expect(formatRegionLabel('')).toBeNull();
    expect(formatRegionLabel(undefined)).toBeNull();
  });
});
