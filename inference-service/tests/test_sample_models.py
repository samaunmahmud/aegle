"""The stand-in models trained on drawings. Training itself takes a minute, so it is not run here."""
import random

import pytest
from app.registry import ADAPTERS
from training import sample_models, train_brain_tumor, train_malaria, train_pneumonia


@pytest.mark.parametrize("model_id", sample_models.SAMPLES)
def test_every_label_has_its_own_captioned_drawing(model_id):
    labels, draw = sample_models.SAMPLES[model_id]
    drawings = [draw(label, random.Random(3)) for label in labels]
    assert all(d.size == (sample_models.SIDE, sample_models.SIDE) and d.mode == "RGB" for d in drawings)
    assert len({d.tobytes() for d in drawings}) == len(labels)


def test_labels_are_the_real_models_labels():
    """Triage ranks by label, so a sample label the real model never gives would have no urgency."""
    real = {t.model_id: set(t.labels) for t in (train_pneumonia.TASK, train_malaria.TASK, train_brain_tumor.TASK)}
    assert {m: set(labels) for m, (labels, _) in sample_models.SAMPLES.items()} == real


@pytest.mark.parametrize("model_id", sample_models.SAMPLES)
def test_existing_weights_are_never_replaced(model_id, tmp_path, monkeypatch):
    monkeypatch.setenv("AEGLE_MODEL_DIR", str(tmp_path))
    weights = tmp_path / ADAPTERS[model_id].WEIGHTS_FILE
    weights.write_bytes(b"real weights")
    sample_models.train(model_id)
    assert weights.read_bytes() == b"real weights"
