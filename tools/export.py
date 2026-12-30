"""Convierte los pesos oficiales de Real-ESRGAN (wdn x4v3) a ONNX y comprueba el resultado."""
import sys
import numpy as np
import onnxruntime as ort
import torch
from torch import nn
from torch.nn import functional as F


class Compact(nn.Module):
    def __init__(self, feat=64, convs=32, scale=4):
        super().__init__()
        self.scale = scale
        self.body = nn.ModuleList([nn.Conv2d(3, feat, 3, 1, 1), nn.PReLU(feat)])
        for _ in range(convs):
            self.body.extend([nn.Conv2d(feat, feat, 3, 1, 1), nn.PReLU(feat)])
        self.body.append(nn.Conv2d(feat, 3 * scale * scale, 3, 1, 1))
        self.up = nn.PixelShuffle(scale)

    def forward(self, x):
        out = x
        for layer in self.body:
            out = layer(out)
        return self.up(out) + F.interpolate(x, scale_factor=self.scale, mode="nearest")


weights, target = sys.argv[1], sys.argv[2]
net = Compact()
net.load_state_dict(torch.load(weights, map_location="cpu", weights_only=True)["params"], strict=True)
net.eval()
torch.onnx.export(net, torch.zeros(1, 3, 144, 144), target, input_names=["in"],
                  output_names=["out"], opset_version=17, dynamo=False)

ramp = np.linspace(0.2, 0.8, 144, dtype=np.float32)
x = np.tile(ramp, (1, 3, 144, 1))
y = ort.InferenceSession(target).run(None, {"in": x})[0]
small = y.reshape(1, 3, 144, 4, 144, 4).mean(axis=(3, 5))
error = float(np.abs(small - x).mean())
print("forma", y.shape, "error medio", error)
assert y.shape == (1, 3, 576, 576) and error < 0.08
