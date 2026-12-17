"""Remember photos a stage has already tried, so they are not retried every run.

Revision ID: a9b0c1d2e3f4
Revises: f8b9c0d1e2f3
"""
from alembic import op
import sqlalchemy as sa

revision = "a9b0c1d2e3f4"
down_revision = "f8b9c0d1e2f3"
branch_labels = None
depends_on = None


def upgrade():
    if "stage_marks" in sa.inspect(op.get_bind()).get_table_names():
        return
    op.create_table(
        "stage_marks",
        sa.Column("photo_id", sa.Integer(), nullable=False),
        sa.Column("stage", sa.String(length=32), nullable=False),
        sa.Column("version", sa.Integer(), nullable=False),
        sa.ForeignKeyConstraint(["photo_id"], ["photos.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("photo_id", "stage"),
    )


def downgrade():
    if "stage_marks" in sa.inspect(op.get_bind()).get_table_names():
        op.drop_table("stage_marks")
