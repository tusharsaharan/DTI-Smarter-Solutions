import { GazeCalibration } from '@/components/GazeCalibration';
import { useAttune } from '@/state/store';
import { Screen } from '@/ui';

export default function GazeCalibrationScreen() {
  const enabled = useAttune((s) => s.features.attention.enabled);

  return (
    <Screen compact back title="Gaze calibration">
      <GazeCalibration enabled={enabled} />
    </Screen>
  );
}
