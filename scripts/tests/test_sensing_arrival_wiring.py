"""The session supplies elapsed time and samples. Only shared decides what they mean."""
import unittest
from pathlib import Path

SENSING = Path(__file__).resolve().parents[2] / 'android/app/src/main/kotlin/org/levarac/beid/sensing'


class SensingArrivalWiringTest(unittest.TestCase):
    def test_opening_is_driven_by_the_admitted_session(self):
        source = (SENSING / 'EventJoinCoordinator.kt').read_text()
        start = source.split('private fun startSensing(')[1].split('private fun handleBarnardEvent')[0]
        self.assertIn('opening.join(', start)
        self.assertIn('opening.reset()', source.split('private fun resetSessionState()')[1])
        self.assertIn('opening.hear(', source.split('private fun handleDetection(')[1].split('onPhaseDecided(previousPhase)')[0])
        self.assertIn('opening.hear(', source.split('internal fun handleSignalStrength(')[1])
        adapter = (SENSING / 'SensingOpening.kt').read_text()
        self.assertIn('import org.levarac.beid.shared.sensing.SensingArrival', adapter)
        for call in ['.advance(', '.hear(', '.frame(', '.createRecord(', '.acknowledge(']:
            self.assertIn(call, adapter)
        self.assertNotRegex(adapter.replace('_', ''), r'\b(?:30000|60000|8000|15000|10000|2000)\b')
