"""CPU controls for the glass audit; no renderer, build or game process."""

from importlib import import_module
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

import numpy as np

from glass_optics import WORLD, eligible, resolve

audit = import_module('Audit-GlassTrace')
prepare = import_module('Prepare-GlassTrace')


class GlassControls(unittest.TestCase):
    def setUp(self):
        self.pose = np.array([[0,0,1,WORLD[0]+2], [0,1,0,WORLD[1]], [-1,0,0,WORLD[2]], [0,0,0,1]])
        self.proj = np.array([[1.,0,0,0],[0,1,0,0],[0,0,-1,-1],[0,0,-1,0]])
        self.size = np.array([3,3])
        self.pixel = (3,3)
        self.taps = {(x,y): self.sample((x,y),self.size,.1) for x in range(3) for y in range(3)}

    def sample(self, xy, size, gray):
        ndc = 2*(np.array(xy)+.5)/size-1
        return [gray, gray, gray, 2*np.sqrt(1+ndc@ndc)]

    def resolve(self, exact):
        return resolve(self.pixel,(6,6),self.size,self.pose,self.proj,self.taps,exact)

    def test_exact_uses_single_viewport_ray(self):
        old,new,accepted = self.resolve(self.sample(self.pixel,(6,6),.2))
        self.assertTrue(accepted)
        np.testing.assert_allclose(new,.2)
        np.testing.assert_allclose(old,.15625)

    def test_missing_and_wrong_plane_use_same_fallback(self):
        for sample in (None,[.2,.2,.2,10],[.2,.2,.2,-1]):
            old,new,accepted = self.resolve(sample)
            self.assertFalse(accepted)
            np.testing.assert_allclose(new,.1)
            np.testing.assert_array_equal(new,old)

    def test_admission_independent_of_pointer_and_partial_window(self):
        self.assertFalse(eligible((1,1),self.taps,self.size))
        self.taps[1,2][3] = 0
        self.assertTrue(eligible((1,1),self.taps,self.size))
        del self.taps[0,0]
        self.assertIsNone(eligible((1,1),self.taps,self.size))

    def test_trace_rejects_missing_slots(self):
        header = 'sequence=73 revision=4 width=3 height=3 x=1 y=1 count=3 overflow=0'
        rows = [header]+[f'sequence=73 slot={i} name={name} i0={p} i1={p} i2=0 f0=0 f1=0 f2=0 f3=0'
                         for i,(name,p) in enumerate((('launch-origin',1),('launch-direction',3),('signal',1)))]
        self.assertEqual(audit.trace_rows(rows,4,(1,1),(3,3),[0,0,0])['signal'],[0]*4)
        with self.assertRaisesRegex(ValueError,'incomplete native trace'):
            audit.trace_rows(rows[:-1],4,(1,1),(3,3),[0,0,0])
        with self.assertRaisesRegex(ValueError,'gap or duplicate'):
            audit.trace_rows([*rows[:-1],rows[2]],4,(1,1),(3,3),[0,0,0])

    def test_shader_only_jar_preserves_other_members(self):
        with tempfile.TemporaryDirectory() as tmp:
            base, new = (Path(tmp)/name for name in ('base.jar','new.jar'))
            with ZipFile(base,'x') as jar:
                for name in prepare.FRAGMENTS:
                    jar.writestr(name,b'\x03\x02\x23\x07old')
                jar.writestr('nested.jar',bytes(range(256)))
            shaders = {name: blob+b'candidate' for name,blob in prepare.fragments(base).items()}
            prepare.stage_jar(base,new,shaders)
            self.assertEqual(prepare.fragments(new),shaders)
            with ZipFile(new) as jar:
                self.assertEqual(jar.read('nested.jar'),bytes(range(256)))
                self.assertEqual(set(jar.namelist()),{'nested.jar',*prepare.FRAGMENTS})


if __name__ == '__main__':
    unittest.main()
